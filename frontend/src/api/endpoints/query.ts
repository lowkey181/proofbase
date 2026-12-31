import { request } from '../client';
import type {
  ConversationDetail,
  ConversationListItem,
  FeedbackPayload,
  PageParams,
  PageResult,
  QueryRequest,
  QueryResponse,
} from '../types';

export const queryApi = {
  /** Synchronous answer (POST /api/query). Streaming goes through streams.streamQuery(). */
  query: (body: QueryRequest) => request<QueryResponse>('/api/query', { method: 'POST', body, timeoutMs: 60_000 }),
  feedback: (payload: FeedbackPayload) =>
    request<Record<string, unknown>>('/api/feedback', { method: 'POST', body: payload }),
  conversations: (kbId: string, params: PageParams = {}) =>
    request<PageResult<ConversationListItem>>('/api/conversations', {
      query: { kbId, page: params.page ?? 0, size: params.size ?? 20 },
    }),
  conversation: (id: string) => request<ConversationDetail>(`/api/conversations/${encodeURIComponent(id)}`),
  renameConversation: (id: string, title: string) =>
    request<{ id: string; title: string }>(`/api/conversations/${encodeURIComponent(id)}`, {
      method: 'PATCH',
      body: { title },
    }),
  deleteConversation: (id: string) =>
    request<{ deleted: boolean; id: string }>(`/api/conversations/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  /** Removes the last persisted user/assistant turn before a server-side regenerate. */
  deleteLastTurn: (id: string) =>
    request<{ conversationId: string; deletedMessageIds: string[]; deletedCount: number }>(
      `/api/conversations/${encodeURIComponent(id)}/messages/last`,
      { method: 'DELETE' },
    ),
};
