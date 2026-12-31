import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError, buildUrl, request, setUnauthorizedHandler } from './client';
import { useSessionStore } from '@/stores/session';

describe('buildUrl', () => {
  it('appends query parameters and skips empty values', () => {
    expect(buildUrl('/api/kbs', { page: 0, size: 20, keyword: undefined, empty: '' })).toBe('/api/kbs?page=0&size=20');
    expect(buildUrl('/api/kbs?x=1', { page: 2 })).toBe('/api/kbs?x=1&page=2');
  });
});

describe('request', () => {
  beforeEach(() => {
    useSessionStore.getState().logout();
    useSessionStore.getState().login({ userId: 'alice', roles: ['admin', 'editor'] }, { token: 'tok-123' });
  });
  afterEach(() => {
    vi.restoreAllMocks();
    setUnauthorizedHandler(null);
  });

  it('unwraps the {code,message,data,traceId} envelope and sends bearer + trace headers', async () => {
    const fetchMock = vi.fn(async (_url: string, init?: RequestInit) => {
      const headers = init?.headers as Record<string, string>;
      expect(headers['Authorization']).toBe('Bearer tok-123');
      expect(headers['X-User-Id']).toBeUndefined();
      expect(headers['X-Roles']).toBeUndefined();
      expect(headers['X-Gateway-Secret']).toBeUndefined();
      expect(headers['X-Trace-Id']).toMatch(/^[0-9a-f]{32}$/);
      return new Response(JSON.stringify({ code: 'OK', message: 'success', data: { items: [], page: 0, size: 20, total: 0 }, traceId: 't1' }), { status: 200 });
    });
    vi.stubGlobal('fetch', fetchMock);
    const data = await request<{ total: number }>('/api/kbs', { query: { page: 0, size: 20 } });
    expect(data.total).toBe(0);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('adds Idempotency-Key on writes', async () => {
    const fetchMock = vi.fn(async (_url: string, init?: RequestInit) => {
      const headers = init?.headers as Record<string, string>;
      expect(headers['Idempotency-Key']).toBeTruthy();
      expect(headers['Content-Type']).toBe('application/json');
      return new Response(JSON.stringify({ code: 'OK', message: 'success', data: {}, traceId: 't' }), { status: 200 });
    });
    vi.stubGlobal('fetch', fetchMock);
    await request('/api/kbs', { method: 'POST', body: { name: 'x' } });
  });

  it('converts backend error envelopes into ApiError with code and traceId', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => new Response(JSON.stringify({ code: 'BUILD_LOCKED', message: 'locked', data: null, traceId: 'tr-9' }), { status: 409 })),
    );
    await expect(request('/api/builds', { method: 'POST', body: {} })).rejects.toMatchObject({ code: 'BUILD_LOCKED', status: 409, traceId: 'tr-9' });
    try {
      await request('/api/builds', { method: 'POST', body: {} });
    } catch (err) {
      expect(err).toBeInstanceOf(ApiError);
      expect((err as ApiError).displayMessage).toBe('该知识空间已有构建进行中');
    }
  });

  it('invokes the unauthorized handler on 401', async () => {
    const handler = vi.fn();
    setUnauthorizedHandler(handler);
    vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify({ code: 'AUTH_UNAUTHENTICATED', message: 'no', data: null, traceId: 't' }), { status: 401 })));
    await expect(request('/api/kbs')).rejects.toMatchObject({ code: 'AUTH_UNAUTHENTICATED' });
    expect(handler).toHaveBeenCalledTimes(1);
  });

  it('maps network failures and timeouts to dedicated codes', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => Promise.reject(new TypeError('failed'))));
    await expect(request('/api/kbs')).rejects.toMatchObject({ code: 'NETWORK_ERROR', status: 0 });

    vi.stubGlobal(
      'fetch',
      vi.fn((_url: string, init?: RequestInit) => new Promise((_resolve, reject) => {
        init?.signal?.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')));
      })),
    );
    await expect(request('/api/kbs', { timeoutMs: 5 })).rejects.toMatchObject({ code: 'TIMEOUT' });
  });

  it('returns raw text for Prometheus endpoints', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response('index_lag_seconds 1\n', { status: 200 })));
    const text = await request<string>('/actuator/prometheus', { responseType: 'text' });
    expect(text).toContain('index_lag_seconds');
  });
});
