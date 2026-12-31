import { request, uploadWithProgress } from '../client';
import type {
  Chunk,
  DocumentDetail,
  DocumentRecord,
  DocumentRevision,
  PageParams,
  PageResult,
  RawTextResult,
  ReparseResult,
  SourceSyncResult,
  UpdateDocumentPayload,
  UploadResult,
} from '../types';

export interface UploadCallbacks {
  onProgress?: (percent: number) => void;
  signal?: AbortSignal;
}

export const documentsApi = {
  /** POST /api/documents (multipart: file, kbId, optional title/tags). Parse happens synchronously on the server. */
  upload: (kbId: string, file: File, options: { title?: string; tags?: string[] } & UploadCallbacks = {}) => {
    const form = new FormData();
    form.append('kbId', kbId);
    form.append('file', file, file.name);
    // 额外提示字段：后端读的是 multipart 文件名，MSW mock 层读这个字段（Spring 侧忽略）。
    form.append('fileName', file.name);
    if (options.title) form.append('title', options.title);
    if (options.tags && options.tags.length > 0) form.append('tags', options.tags.join(','));
    return uploadWithProgress<UploadResult>('/api/documents', form, {
      onProgress: options.onProgress,
      signal: options.signal,
      timeoutMs: 180_000,
    });
  },
  get: (id: string) => request<DocumentDetail>(`/api/documents/${encodeURIComponent(id)}`),
  update: (id: string, payload: UpdateDocumentPayload) =>
    request<DocumentRecord>(`/api/documents/${encodeURIComponent(id)}`, { method: 'PUT', body: payload }),
  remove: (id: string) =>
    request<Record<string, unknown>>(`/api/documents/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  uploadNewRevision: (id: string, file: File, callbacks: UploadCallbacks = {}) => {
    const form = new FormData();
    form.append('file', file, file.name);
    form.append('fileName', file.name);
    return uploadWithProgress<UploadResult>(`/api/documents/${encodeURIComponent(id)}/revisions`, form, {
      onProgress: callbacks.onProgress,
      signal: callbacks.signal,
      timeoutMs: 180_000,
    });
  },
  revisions: (id: string, params: PageParams = {}) =>
    request<PageResult<DocumentRevision>>(`/api/documents/${encodeURIComponent(id)}/revisions`, {
      query: { page: params.page ?? 0, size: params.size ?? 20 },
    }),
  /** Backend returns the complete chunk list of the document's active revision (no server-side paging). */
  chunks: (id: string) => request<Chunk[]>(`/api/documents/${encodeURIComponent(id)}/chunks`),
  chunksByRevision: (id: string, revisionId: string) =>
    request<Chunk[]>(`/api/documents/${encodeURIComponent(id)}/revisions/${encodeURIComponent(revisionId)}/chunks`),
  rawText: (id: string, revisionId?: string | null) =>
    request<RawTextResult>(`/api/documents/${encodeURIComponent(id)}/raw`, {
      query: { revisionId: revisionId || undefined },
      timeoutMs: 30_000,
    }),
  rebuild: (id: string) =>
    request<{ buildTaskId: string }>(`/api/documents/${encodeURIComponent(id)}/rebuild`, { method: 'POST' }),
  reparse: (docId: string, revisionId: string) =>
    request<ReparseResult>(
      `/api/documents/${encodeURIComponent(docId)}/revisions/${encodeURIComponent(revisionId)}/reparse`,
      { method: 'POST' },
    ),
  sourceSync: (id: string) =>
    request<SourceSyncResult>(`/api/documents/${encodeURIComponent(id)}/source-sync`, { method: 'POST' }),
};
