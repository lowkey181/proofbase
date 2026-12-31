import { useCallback, useRef, useState } from 'react';
import { ApiError } from '@/api/client';
import { streamQuery, type CitationEvent, type DeltaEvent, type DoneEvent, type ErrorEvent, type MetaEvent, type ReplaceEvent } from '@/api/streams';
import type { QueryRequest } from '@/api/types';

export type StreamFinishReason = 'done' | 'error' | 'aborted' | 'interrupted';

export interface ChatStreamCallbacks {
  onMeta?: (event: MetaEvent) => void;
  onDelta?: (event: DeltaEvent) => void;
  onReplace?: (event: ReplaceEvent) => void;
  onCitation?: (event: CitationEvent) => void;
  onDone?: (event: DoneEvent) => void;
  onError?: (event: ErrorEvent) => void;
  onFinish?: (reason: StreamFinishReason) => void;
}

/**
 * Streaming controller (F-CHAT-02 / F-CHAT-06): wraps streamQuery with an AbortController so the stop button
 * cancels the downstream request, and normalises aborts / dropped connections into a finish reason.
 */
export function useChatStream() {
  const controllerRef = useRef<AbortController | null>(null);
  const [streaming, setStreaming] = useState(false);

  const start = useCallback(async (body: QueryRequest, callbacks: ChatStreamCallbacks) => {
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    setStreaming(true);
    let hadError = false;
    try {
      await streamQuery(
        body,
        {
          onMeta: callbacks.onMeta,
          onDelta: callbacks.onDelta,
          onReplace: callbacks.onReplace,
          onCitation: callbacks.onCitation,
          onDone: callbacks.onDone,
          onError: (event) => {
            hadError = true;
            callbacks.onError?.(event);
          },
        },
        { signal: controller.signal },
      );
      callbacks.onFinish?.(hadError ? 'error' : 'done');
    } catch (err) {
      if (err instanceof DOMException && err.name === 'AbortError') {
        callbacks.onFinish?.('aborted');
      } else if (err instanceof ApiError) {
        hadError = true;
        callbacks.onError?.({ type: 'error', code: err.code, message: err.message, traceId: err.traceId });
        callbacks.onFinish?.(err.code === 'STREAM_INTERRUPTED' ? 'interrupted' : 'error');
      } else {
        hadError = true;
        callbacks.onError?.({ type: 'error', code: 'UNKNOWN', message: err instanceof Error ? err.message : '流式请求失败', traceId: '' });
        callbacks.onFinish?.('error');
      }
    } finally {
      if (controllerRef.current === controller) {
        controllerRef.current = null;
        setStreaming(false);
      }
    }
  }, []);

  const stop = useCallback(() => {
    controllerRef.current?.abort();
  }, []);

  return { start, stop, streaming };
}
