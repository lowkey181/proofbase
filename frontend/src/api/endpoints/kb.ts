import { request } from '../client';
import type {
  AclEntry,
  AddMemberPayload,
  CreateKbPayload,
  DeletedKb,
  Deployment,
  DocumentListParams,
  DocumentRecord,
  DocumentSummary,
  Kb,
  KbMember,
  PageParams,
  PageResult,
} from '../types';

export const kbApi = {
  list: (params: PageParams & { q?: string } = {}) =>
    request<PageResult<Kb>>('/api/kbs', { query: { q: params.q, page: params.page ?? 0, size: params.size ?? 20 } }),
  deleted: () => request<DeletedKb[]>('/api/kbs/deleted'),
  restore: (id: string) => request<{ restored: boolean; id: string; restoredDocuments: number }>(`/api/kbs/${encodeURIComponent(id)}/restore`, { method: 'POST' }),
  documentCounts: () => request<Record<string, number>>('/api/kbs/document-counts'),
  get: (id: string) => request<Kb>(`/api/kbs/${encodeURIComponent(id)}`),
  create: (payload: CreateKbPayload) => request<Kb>('/api/kbs', { method: 'POST', body: payload }),
  update: (id: string, payload: Partial<CreateKbPayload>) =>
    request<Kb>(`/api/kbs/${encodeURIComponent(id)}`, { method: 'PUT', body: payload }),
  remove: (id: string, cascade = false, reason?: string) =>
    request<Record<string, unknown>>(`/api/kbs/${encodeURIComponent(id)}`, {
      method: 'DELETE',
      query: { cascade, reason: reason?.trim() || undefined },
    }),
  setAcl: (id: string, acl: AclEntry[]) =>
    request<Kb>(`/api/kbs/${encodeURIComponent(id)}/acl`, { method: 'PUT', body: { acl } }),
  members: (id: string) => request<KbMember[]>(`/api/kbs/${encodeURIComponent(id)}/members`),
  addMember: (id: string, payload: AddMemberPayload) =>
    request<KbMember[]>(`/api/kbs/${encodeURIComponent(id)}/members`, { method: 'POST', body: payload }),
  removeMember: (id: string, principalType: string, principalId: string) =>
    request<KbMember[]>(
      `/api/kbs/${encodeURIComponent(id)}/members/${encodeURIComponent(principalType)}/${encodeURIComponent(principalId)}`,
      { method: 'DELETE' },
    ),
  documents: (id: string, params: DocumentListParams = {}) =>
    request<PageResult<DocumentRecord>>(`/api/kbs/${encodeURIComponent(id)}/documents`, {
      query: {
        q: params.q,
        tag: params.tag,
        status: params.status,
        sort: params.sort,
        order: params.order,
        page: params.page ?? 0,
        size: params.size ?? 20,
      },
    }),
  documentSummaries: (id: string, params: DocumentListParams = {}) =>
    request<PageResult<DocumentSummary>>(`/api/kbs/${encodeURIComponent(id)}/documents/summaries`, {
      query: {
        q: params.q,
        tag: params.tag,
        status: params.status,
        sort: params.sort,
        order: params.order,
        page: params.page ?? 0,
        size: params.size ?? 20,
      },
    }),
  deployments: (id: string, params: PageParams = {}) =>
    request<PageResult<Deployment>>(`/api/kbs/${encodeURIComponent(id)}/deployments`, {
      query: { page: params.page ?? 0, size: params.size ?? 20 },
    }),
};
