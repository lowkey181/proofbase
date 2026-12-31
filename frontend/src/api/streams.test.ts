import { describe, expect, it, vi, afterEach } from 'vitest';
import { createSseParser, normalizeSseEvent, streamQuery, type StreamEvent } from './streams';
import { ApiError } from './client';

function collect(): { events: Array<{ event: string; data: string }>; push: (chunk: string) => void; flush: () => void } {
  const events: Array<{ event: string; data: string }> = [];
  const parser = createSseParser((e) => events.push({ event: e.event, data: e.data }));
  return { events, push: parser.push, flush: parser.flush };
}

describe('createSseParser', () => {
  it('parses frames split across chunks and CRLF line endings', () => {
    const c = collect();
    c.push('event:meta\r\ndata:{"traceId":"t1"}\r\n\r\nevent:del');
    c.push('ta\r\ndata:{"delta":"你好"}\r\n\r\n');
    expect(c.events).toEqual([
      { event: 'meta', data: '{"traceId":"t1"}' },
      { event: 'delta', data: '{"delta":"你好"}' },
    ]);
  });

  it('ignores comment lines and joins multi-line data fields', () => {
    const c = collect();
    c.push(': heartbeat\n\nevent:note\ndata:line1\ndata:line2\n\n');
    expect(c.events).toEqual([{ event: 'note', data: 'line1\nline2' }]);
  });

  it('flushes a trailing frame without a blank line', () => {
    const c = collect();
    c.push('event:done\ndata:{"ok":true}');
    c.flush();
    expect(c.events).toEqual([{ event: 'done', data: '{"ok":true}' }]);
  });
});

describe('normalizeSseEvent', () => {
  it('maps backend delta/done/error payloads to the normalised contract', () => {
    const delta = normalizeSseEvent({ event: 'delta', data: '{"delta":"abc"}' }, 't');
    expect(delta).toEqual({ type: 'delta', text: 'abc' });
    const done = normalizeSseEvent(
      { event: 'done', data: '{"traceId":"t9","answer":"ans","citations":[1],"insufficientEvidence":false,"tokens":484,"latencyMs":28,"firstByteMs":12,"firstDeltaMs":14}' },
      't',
    );
    expect(done).toMatchObject({ type: 'done', traceId: 't9', tokens: 484, latencyMs: 28, ttftMs: 14, citationIndexes: [1] });
    const err = normalizeSseEvent({ event: 'error', data: '{"code":"MODEL_UNAVAILABLE","message":"down"}' }, 't');
    expect(err).toMatchObject({ type: 'error', code: 'MODEL_UNAVAILABLE', traceId: 't' });
    expect(normalizeSseEvent({ event: 'unknown', data: '{}' }, 't')).toBeNull();
  });
});

function sseResponse(frames: string[]): Response {
  const encoder = new TextEncoder();
  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      frames.forEach((f) => controller.enqueue(encoder.encode(f)));
      controller.close();
    },
  });
  return new Response(stream, { status: 200, headers: { 'Content-Type': 'text/event-stream' } });
}

describe('streamQuery', () => {
  afterEach(() => vi.restoreAllMocks());

  it('dispatches meta, delta, citation and done events', async () => {
    const frames = [
      'event:meta\ndata:{"traceId":"t1","intent":"SEMANTIC","sessionId":"c1"}\n\n',
      'event:delta\ndata:{"delta":"一线城市"}\n\n',
      'event:delta\ndata:{"delta":"600元 [1]"}\n\n',
      'event:citation\ndata:{"index":1,"chunkId":"ck1","docId":"d1","title":"制度","pageNo":1,"sectionPath":"住宿","quote":"600元"}\n\n',
      'event:done\ndata:{"traceId":"t1","answer":"一线城市600元 [1]","citations":[1],"insufficientEvidence":false,"tokens":100,"latencyMs":20,"firstByteMs":8,"firstDeltaMs":9}\n\n',
    ];
    vi.stubGlobal('fetch', vi.fn(async () => sseResponse(frames)));
    const events: StreamEvent[] = [];
    await streamQuery({ kbId: 'kb', query: 'q' }, { onEvent: (e) => events.push(e) });
    expect(events.map((e) => e.type)).toEqual(['meta', 'delta', 'delta', 'citation', 'done']);
    const done = events.find((e) => e.type === 'done');
    expect(done).toMatchObject({ answer: '一线城市600元 [1]', tokens: 100 });
  });

  it('normalizes and dispatches a replace event used by streamed answer repair', async () => {
    expect(normalizeSseEvent({ event: 'replace', data: '{"answer":"修正后的答案"}' }, 't')).toEqual({
      type: 'replace',
      text: '修正后的答案',
    });
    const frames = [
      'event:meta\ndata:{"traceId":"t1"}\n\n',
      'event:delta\ndata:{"delta":"旧答案"}\n\n',
      'event:replace\ndata:{"answer":"修正后的答案"}\n\n',
      'event:done\ndata:{"traceId":"t1","answer":"修正后的答案","citations":[],"insufficientEvidence":false,"tokens":10,"latencyMs":5,"firstByteMs":2,"firstDeltaMs":3}\n\n',
    ];
    vi.stubGlobal('fetch', vi.fn(async () => sseResponse(frames)));
    const replaced: string[] = [];
    await streamQuery({ kbId: 'kb', query: 'q' }, { onReplace: (e) => replaced.push(e.text) });
    expect(replaced).toEqual(['修正后的答案']);
  });

  it('throws STREAM_INTERRUPTED when the stream ends without a terminal frame', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => sseResponse(['event:delta\ndata:{"delta":"half"}\n\n'])));
    await expect(streamQuery({ kbId: 'kb', query: 'q' }, {})).rejects.toMatchObject({ code: 'STREAM_INTERRUPTED' });
  });

  it('surfaces backend error frames through onError without throwing', async () => {
    const frames = [
      'event:meta\ndata:{"traceId":"t1"}\n\n',
      'event:error\ndata:{"code":"GENERATION_FORMAT_INVALID","message":"bad"}\n\n',
    ];
    vi.stubGlobal('fetch', vi.fn(async () => sseResponse(frames)));
    const errors: string[] = [];
    await streamQuery({ kbId: 'kb', query: 'q' }, { onError: (e) => errors.push(e.code) });
    expect(errors).toEqual(['GENERATION_FORMAT_INVALID']);
  });

  it('throws ApiError with the backend code for non-2xx responses', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => new Response(JSON.stringify({ code: 'AUTH_FORBIDDEN', message: 'no', data: null, traceId: 't' }), { status: 403 })),
    );
    await expect(streamQuery({ kbId: 'kb', query: 'q' }, {})).rejects.toBeInstanceOf(ApiError);
    await expect(streamQuery({ kbId: 'kb', query: 'q' }, {})).rejects.toMatchObject({ code: 'AUTH_FORBIDDEN', status: 403 });
  });

  it('rethrows AbortError when the caller stops the stream', async () => {
    const controller = new AbortController();
    vi.stubGlobal(
      'fetch',
      vi.fn(async (_url: string, init?: RequestInit) => {
        const signal = init?.signal;
        const stream = new ReadableStream<Uint8Array>({
          start(s) {
            s.enqueue(new TextEncoder().encode('event:meta\ndata:{"traceId":"t"}\n\n'));
            signal?.addEventListener('abort', () => s.error(new DOMException('Aborted', 'AbortError')));
          },
        });
        return new Response(stream, { status: 200 });
      }),
    );
    const promise = streamQuery({ kbId: 'kb', query: 'q' }, {}, { signal: controller.signal });
    controller.abort();
    await expect(promise).rejects.toMatchObject({ name: 'AbortError' });
  });
});
