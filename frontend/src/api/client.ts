import type { ApiEnvelope } from './types';
import { errorMessage } from './dictionaries';
import { getSessionToken, useSessionStore } from '@/stores/session';
import { newIdempotencyKey, newTraceId } from '@/utils/id';

/**
 * Request layer (spec section 7): base path, identity headers, timeout, error-code conversion, traceId
 * generation/propagation and idempotency keys. Components never call fetch directly.
 *
 * Backend adaptation: callers authenticate with an opaque session token from POST /api/auth/login sent as
 * Authorization: Bearer; the backend returns the envelope { code, message, data, traceId } with 0-based pagination.
 */
export const API_BASE: string = (import.meta.env.VITE_API_BASE as string | undefined) ?? '';

export type QueryParams = Record<string, string | number | boolean | null | undefined>;

export interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'DELETE' | 'PATCH';
  body?: unknown;
  query?: QueryParams;
  headers?: Record<string, string>;
  signal?: AbortSignal;
  timeoutMs?: number;
  /** 'text' returns the raw body without envelope unwrapping (e.g. Prometheus exposition text). */
  responseType?: 'json' | 'text';
  traceId?: string;
  /** Skips the global 401 handler (used by the login probe). */
  skipUnauthorizedHandler?: boolean;
}

export class ApiError extends Error {
  readonly code: string;
  readonly status: number;
  readonly traceId: string;

  constructor(code: string, message: string, status: number, traceId: string) {
    super(message);
    this.name = 'ApiError';
    this.code = code;
    this.status = status;
    this.traceId = traceId;
  }

  /** Message from the local dictionary; never depends on backend prose. */
  get displayMessage(): string {
    return errorMessage(this.code, this.message);
  }
}

type UnauthorizedHandler = () => void;

let unauthorizedHandler: UnauthorizedHandler | null = null;

export function setUnauthorizedHandler(handler: UnauthorizedHandler | null): void {
  unauthorizedHandler = handler;
}

function defaultUnauthorizedHandler(): void {
  useSessionStore.getState().logout();
  if (typeof window !== 'undefined' && !window.location.pathname.startsWith('/login')) {
    const redirect = encodeURIComponent(window.location.pathname + window.location.search);
    window.location.assign(`/login?redirect=${redirect}`);
  }
}

/** Triggers the registered 401 handler (used by the SSE layer, which bypasses request()). */
export function notifyUnauthorized(): void {
  if (unauthorizedHandler) unauthorizedHandler();
  else defaultUnauthorizedHandler();
}

export function buildUrl(path: string, query?: QueryParams): string {
  const base = /^https?:\/\//i.test(path) ? path : `${API_BASE}${path}`;
  if (!query) return base;
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(query)) {
    if (value === undefined || value === null || value === '') continue;
    params.append(key, String(value));
  }
  const qs = params.toString();
  return qs ? `${base}${base.includes('?') ? '&' : '?'}${qs}` : base;
}

function authHeaders(): Record<string, string> {
  const token = getSessionToken();
  return token ? { Authorization: `Bearer ${token}` } : {};
}

const WRITE_METHODS = new Set(['POST', 'PUT', 'DELETE', 'PATCH']);

function parseEnvelope<T>(text: string, status: number, headerTraceId: string | null): T {
  let envelope: ApiEnvelope<T> | null = null;
  try {
    envelope = text ? (JSON.parse(text) as ApiEnvelope<T>) : null;
  } catch {
    envelope = null;
  }
  if (envelope && typeof envelope.code === 'string') {
    if (envelope.code === 'OK') return envelope.data;
    throw new ApiError(envelope.code, envelope.message, status, envelope.traceId || headerTraceId || '');
  }
  throw new ApiError('UNKNOWN', `响应格式不符合契约（HTTP ${status}）`, status, headerTraceId || '');
}

function handleErrorResponse(response: Response, text: string, traceHeader: string | null, skipUnauthorized = false): never {
  let code = `HTTP_${response.status}`;
  let message = '';
  let traceId = traceHeader || '';
  try {
    const parsed = text ? (JSON.parse(text) as Partial<ApiEnvelope<unknown>>) : null;
    if (parsed && typeof parsed.code === 'string') {
      code = parsed.code;
      message = parsed.message || '';
      traceId = parsed.traceId || traceId;
    }
  } catch {
    // 非 JSON 错误响应体：保留 HTTP_<status>
  }
  if (response.status === 401 && !skipUnauthorized) {
    if (unauthorizedHandler) unauthorizedHandler();
    else defaultUnauthorizedHandler();
  }
  throw new ApiError(code, message || errorMessage(code), response.status, traceId);
}

export async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const method = options.method ?? 'GET';
  const traceId = options.traceId ?? newTraceId();
  const headers: Record<string, string> = {
    Accept: options.responseType === 'text' ? 'text/plain, */*' : 'application/json',
    'X-Trace-Id': traceId,
    ...authHeaders(),
    ...(options.headers || {}),
  };
  if (options.body !== undefined) {
    headers['Content-Type'] = headers['Content-Type'] ?? 'application/json';
  }
  if (WRITE_METHODS.has(method) && !headers['Idempotency-Key']) {
    headers['Idempotency-Key'] = newIdempotencyKey();
  }

  const controller = new AbortController();
  let timedOut = false;
  const timeoutMs = options.timeoutMs ?? 30_000;
  const timer = setTimeout(() => {
    timedOut = true;
    controller.abort();
  }, timeoutMs);
  const onCallerAbort = () => controller.abort();
  if (options.signal) {
    if (options.signal.aborted) controller.abort();
    else options.signal.addEventListener('abort', onCallerAbort, { once: true });
  }

  let response: Response;
  try {
    response = await fetch(buildUrl(path, options.query), {
      method,
      headers,
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
      signal: controller.signal,
    });
  } catch (err) {
    if (options.signal?.aborted) throw err;
    if (timedOut) throw new ApiError('TIMEOUT', errorMessage('TIMEOUT'), 0, traceId);
    throw new ApiError('NETWORK_ERROR', errorMessage('NETWORK_ERROR'), 0, traceId);
  } finally {
    clearTimeout(timer);
    options.signal?.removeEventListener('abort', onCallerAbort);
  }

  const headerTrace = response.headers.get('X-Trace-Id');
  const text = await response.text();
  if (!response.ok) {
    handleErrorResponse(response, text, headerTrace, options.skipUnauthorizedHandler === true);
  }
  if (options.responseType === 'text') {
    return text as unknown as T;
  }
  return parseEnvelope<T>(text, response.status, headerTrace);
}

export interface UploadOptions {
  onProgress?: (percent: number) => void;
  signal?: AbortSignal;
  timeoutMs?: number;
}

/** Multipart upload with real progress events (XMLHttpRequest exposes upload progress; fetch does not). */
export function uploadWithProgress<T>(path: string, formData: FormData, options: UploadOptions = {}): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    const traceId = newTraceId();
    xhr.open('POST', buildUrl(path), true);
    xhr.timeout = options.timeoutMs ?? 120_000;
    Object.entries(authHeaders()).forEach(([k, v]) => xhr.setRequestHeader(k, v));
    xhr.setRequestHeader('X-Trace-Id', traceId);
    xhr.setRequestHeader('Idempotency-Key', newIdempotencyKey());
    xhr.setRequestHeader('Accept', 'application/json');
    xhr.upload.onprogress = (event) => {
      if (event.lengthComputable && options.onProgress) {
        options.onProgress(Math.round((event.loaded / event.total) * 100));
      }
    };
    xhr.onload = () => {
      const headerTrace = xhr.getResponseHeader('X-Trace-Id');
      if (xhr.status >= 200 && xhr.status < 300) {
        try {
          resolve(parseEnvelope<T>(xhr.responseText, xhr.status, headerTrace));
        } catch (err) {
          reject(err);
        }
      } else {
        try {
          handleErrorResponse(new Response(xhr.responseText, { status: xhr.status }), xhr.responseText, headerTrace);
        } catch (err) {
          reject(err);
        }
      }
    };
    xhr.onerror = () => reject(new ApiError('NETWORK_ERROR', errorMessage('NETWORK_ERROR'), 0, traceId));
    xhr.ontimeout = () => reject(new ApiError('TIMEOUT', errorMessage('TIMEOUT'), 0, traceId));
    xhr.onabort = () => reject(new DOMException('Aborted', 'AbortError'));
    if (options.signal) {
      if (options.signal.aborted) {
        reject(new DOMException('Aborted', 'AbortError'));
        return;
      }
      options.signal.addEventListener('abort', () => xhr.abort(), { once: true });
    }
    xhr.send(formData);
  });
}

/** Builds auth + trace headers for the SSE fetch (which does not go through request()). */
export function streamHeaders(traceId: string, extra?: Record<string, string>): Record<string, string> {
  return {
    'Content-Type': 'application/json',
    Accept: 'text/event-stream',
    'X-Trace-Id': traceId,
    'Idempotency-Key': newIdempotencyKey(),
    ...authHeaders(),
    ...(extra || {}),
  };
}
