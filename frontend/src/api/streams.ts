import { API_BASE, ApiError, notifyUnauthorized, streamHeaders } from './client';
import { errorMessage } from './dictionaries';
import type { Citation, QueryRequest } from './types';
import { newTraceId } from '@/utils/id';

/**
 * SSE frame parser for `fetch` + ReadableStream (EventSource cannot POST or send identity headers).
 * Handles frames split across chunks, comment lines (`:`), multi-line `data:` fields and CRLF line endings.
 */
export interface RawSseEvent {
  event: string;
  data: string;
  id?: string;
}

export interface SseParser {
  push(chunk: string): void;
  flush(): void;
}

export function createSseParser(onEvent: (event: RawSseEvent) => void): SseParser {
  let buffer = '';
  let eventName = '';
  let dataLines: string[] = [];
  let lastId: string | undefined;

  const dispatch = () => {
    if (dataLines.length > 0 || eventName) {
      const payload: RawSseEvent = {
        event: eventName || 'message',
        data: dataLines.join('\n'),
      };
      if (lastId !== undefined) payload.id = lastId;
      onEvent(payload);
    }
    eventName = '';
    dataLines = [];
  };

  const processLine = (rawLine: string) => {
    const line = rawLine.endsWith('\r') ? rawLine.slice(0, -1) : rawLine;
    if (line === '') {
      dispatch();
      return;
    }
    if (line.startsWith(':')) {
      // 注释 / 心跳行，直接忽略
      return;
    }
    const colon = line.indexOf(':');
    const field = colon === -1 ? line : line.slice(0, colon);
    let value = colon === -1 ? '' : line.slice(colon + 1);
    if (value.startsWith(' ')) value = value.slice(1);
    switch (field) {
      case 'event':
        eventName = value;
        break;
      case 'data':
        dataLines.push(value);
        break;
      case 'id':
        lastId = value;
        break;
      default:
        break;
    }
  };

  return {
    push(chunk: string) {
      buffer += chunk;
      let idx = buffer.indexOf('\n');
      while (idx !== -1) {
        processLine(buffer.slice(0, idx));
        buffer = buffer.slice(idx + 1);
        idx = buffer.indexOf('\n');
      }
    },
    flush() {
      if (buffer.length > 0) {
        processLine(buffer);
        buffer = '';
      }
      dispatch();
    },
  };
}

// ---------- 归一化后的流事件（后端事件名 + 载荷适配） ----------

export interface MetaEvent {
  type: 'meta';
  traceId: string;
  intent?: string;
  exactMatch?: boolean;
  degraded?: boolean;
  failedPaths?: string[];
  sessionId?: string;
  cached?: boolean;
}

export interface DeltaEvent {
  type: 'delta';
  text: string;
}

export interface ReplaceEvent {
  type: 'replace';
  text: string;
}

export interface CitationEvent {
  type: 'citation';
  citation: Citation;
}

export interface UsageEvent {
  type: 'usage';
  totalTokens: number;
  promptTokens?: number;
  completionTokens?: number;
  cost?: number;
}

export interface DoneEvent {
  type: 'done';
  traceId: string;
  answer: string;
  citationIndexes: number[];
  insufficientEvidence: boolean;
  insufficientReason?: string | null;
  tokens: number;
  promptTokens?: number;
  completionTokens?: number;
  usageEstimated?: boolean;
  latencyMs: number;
  ttftMs: number | null;
  firstByteMs: number | null;
}

export interface ErrorEvent {
  type: 'error';
  code: string;
  message: string;
  traceId: string;
}

export type StreamEvent = MetaEvent | DeltaEvent | ReplaceEvent | CitationEvent | UsageEvent | DoneEvent | ErrorEvent;

function parseJson(data: string): Record<string, unknown> | null {
  try {
    const parsed = JSON.parse(data) as unknown;
    return parsed && typeof parsed === 'object' ? (parsed as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}

function asString(value: unknown): string | undefined {
  return typeof value === 'string' ? value : value === undefined || value === null ? undefined : String(value);
}

function asNumber(value: unknown): number | undefined {
  return typeof value === 'number' && Number.isFinite(value) ? value : undefined;
}

/**
 * Maps a raw backend SSE frame to a normalised event.
 * Backend events: meta, delta ({delta}), citation (Citation), done ({tokens, latencyMs, firstByteMs, firstDeltaMs}),
 * error ({code, message}). The spec's stage/usage events do not exist on the wire; usage is derived from `done`
 * and the stage timeline is loaded from GET /api/traces/{traceId} once the stream finishes.
 */
export function normalizeSseEvent(raw: RawSseEvent, fallbackTraceId: string): StreamEvent | null {
  const payload = parseJson(raw.data) ?? {};
  switch (raw.event) {
    case 'meta': {
      return {
        type: 'meta',
        traceId: asString(payload.traceId) ?? fallbackTraceId,
        intent: asString(payload.intent),
        exactMatch: typeof payload.exactMatch === 'boolean' ? payload.exactMatch : undefined,
        degraded: typeof payload.degraded === 'boolean' ? payload.degraded : undefined,
        failedPaths: Array.isArray(payload.failedPaths) ? payload.failedPaths.map(String) : undefined,
        sessionId: asString(payload.sessionId),
        cached: typeof payload.cached === 'boolean' ? payload.cached : undefined,
      };
    }
    case 'delta': {
      const text = asString(payload.delta) ?? asString(payload.text) ?? '';
      return { type: 'delta', text };
    }
    case 'replace': {
      return { type: 'replace', text: asString(payload.answer) ?? asString(payload.text) ?? '' };
    }
    case 'citation': {
      const citation: Citation = {
        index: asNumber(payload.index) ?? 0,
        chunkId: asString(payload.chunkId) ?? '',
        docId: asString(payload.docId) ?? '',
        title: asString(payload.title) ?? null,
        pageNo: asNumber(payload.pageNo) ?? null,
        sectionPath: asString(payload.sectionPath) ?? null,
        quote: asString(payload.quote) ?? null,
      };
      return { type: 'citation', citation };
    }
    case 'usage': {
      return {
        type: 'usage',
        totalTokens: asNumber(payload.totalTokens) ?? 0,
        promptTokens: asNumber(payload.promptTokens),
        completionTokens: asNumber(payload.completionTokens),
        cost: asNumber(payload.cost),
      };
    }
    case 'done': {
      const tokens = asNumber(payload.tokens) ?? 0;
      const latencyMs = asNumber(payload.latencyMs) ?? 0;
      const firstDeltaMs = asNumber(payload.firstDeltaMs);
      const firstByteMs = asNumber(payload.firstByteMs);
      return {
        type: 'done',
        traceId: asString(payload.traceId) ?? fallbackTraceId,
        answer: asString(payload.answer) ?? '',
        citationIndexes: Array.isArray(payload.citations) ? payload.citations.map((n) => Number(n)) : [],
        insufficientEvidence: payload.insufficientEvidence === true,
        insufficientReason: asString(payload.insufficientReason) ?? null,
        tokens,
        promptTokens: asNumber(payload.promptTokens),
        completionTokens: asNumber(payload.completionTokens),
        usageEstimated: typeof payload.usageEstimated === 'boolean' ? payload.usageEstimated : undefined,
        latencyMs,
        ttftMs: firstDeltaMs ?? firstByteMs ?? null,
        firstByteMs: firstByteMs ?? null,
      };
    }
    case 'error': {
      const code = asString(payload.code) ?? 'UNKNOWN';
      return {
        type: 'error',
        code,
        message: asString(payload.message) ?? errorMessage(code),
        traceId: asString(payload.traceId) ?? fallbackTraceId,
      };
    }
    default:
      return null;
  }
}

export interface StreamHandlers {
  onEvent?: (event: StreamEvent) => void;
  onMeta?: (event: MetaEvent) => void;
  onDelta?: (event: DeltaEvent) => void;
  onReplace?: (event: ReplaceEvent) => void;
  onCitation?: (event: CitationEvent) => void;
  onUsage?: (event: UsageEvent) => void;
  onDone?: (event: DoneEvent) => void;
  onError?: (event: ErrorEvent) => void;
}

export interface StreamOptions {
  signal?: AbortSignal;
  traceId?: string;
}

/**
 * POST /api/query/stream via fetch + ReadableStream.
 * Resolves when the stream ends after a `done` or `error` frame; throws ApiError('STREAM_INTERRUPTED') when the
 * connection drops before a terminal frame, and rethrows the original AbortError when the caller aborts.
 */
export async function streamQuery(
  body: QueryRequest,
  handlers: StreamHandlers,
  options: StreamOptions = {},
): Promise<void> {
  const traceId = options.traceId ?? newTraceId();
  let response: Response;
  try {
    response = await fetch(`${API_BASE}/api/query/stream`, {
      method: 'POST',
      headers: streamHeaders(traceId),
      body: JSON.stringify(body),
      signal: options.signal,
    });
  } catch (err) {
    if (options.signal?.aborted) throw err;
    throw new ApiError('NETWORK_ERROR', errorMessage('NETWORK_ERROR'), 0, traceId);
  }

  if (!response.ok) {
    const text = await response.text();
    let code = `HTTP_${response.status}`;
    let message = errorMessage(code);
    let trace = response.headers.get('X-Trace-Id') || traceId;
    try {
      const parsed = JSON.parse(text) as { code?: string; message?: string; traceId?: string };
      if (parsed.code) code = parsed.code;
      if (parsed.message) message = parsed.message;
      if (parsed.traceId) trace = parsed.traceId;
    } catch {
      // 保留默认值
    }
    if (response.status === 401) notifyUnauthorized();
    throw new ApiError(code, message, response.status, trace);
  }
  if (!response.body) {
    throw new ApiError('STREAM_INTERRUPTED', errorMessage('STREAM_INTERRUPTED'), response.status, traceId);
  }

  const reader = response.body.getReader();
  const decoder = new TextDecoder('utf-8');
  let terminal = false;
  let streamError: ErrorEvent | null = null;

  const dispatch = (raw: RawSseEvent) => {
    const event = normalizeSseEvent(raw, traceId);
    if (!event) return;
    handlers.onEvent?.(event);
    switch (event.type) {
      case 'meta':
        handlers.onMeta?.(event);
        break;
      case 'delta':
        handlers.onDelta?.(event);
        break;
      case 'replace':
        handlers.onReplace?.(event);
        break;
      case 'citation':
        handlers.onCitation?.(event);
        break;
      case 'usage':
        handlers.onUsage?.(event);
        break;
      case 'done':
        terminal = true;
        handlers.onUsage?.({ type: 'usage', totalTokens: event.tokens });
        handlers.onDone?.(event);
        break;
      case 'error':
        terminal = true;
        streamError = event;
        handlers.onError?.(event);
        break;
      default:
        break;
    }
  };

  const parser = createSseParser(dispatch);
  try {
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      if (value) parser.push(decoder.decode(value, { stream: true }));
    }
    parser.push(decoder.decode());
    parser.flush();
  } catch (err) {
    if (options.signal?.aborted) throw err;
    throw new ApiError('STREAM_INTERRUPTED', errorMessage('STREAM_INTERRUPTED'), 0, traceId);
  }

  if (options.signal?.aborted) {
    throw new DOMException('Aborted', 'AbortError');
  }
  if (!terminal) {
    throw new ApiError('STREAM_INTERRUPTED', errorMessage('STREAM_INTERRUPTED'), 0, traceId);
  }
  if (streamError) {
    // 通过 onError 抛出，由调用方决定怎么展示
    return;
  }
}
