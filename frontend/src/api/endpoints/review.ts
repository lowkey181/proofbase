import { request } from '../client';
import type { PageParams, PageResult, ReviewResolvePayload, ReviewTask } from '../types';

export const reviewApi = {
  listTasks: (filters: { status?: string; type?: string } = {}, params: PageParams = {}) =>
    request<PageResult<ReviewTask>>('/api/review-tasks', {
      query: {
        status: filters.status,
        type: filters.type,
        page: params.page ?? 0,
        size: params.size ?? 20,
      },
    }),
  /**
   * Backend accepts APPROVE / REJECT (normalised to APPROVED / REJECTED) and, for GRAPH_RELATION tasks, optional
   * relationType / reverseDirection / confidence corrections; approving PARSE_FAIL re-parses the revision and
   * approving CHUNK_VALIDATION resets the revision to PARSED for re-chunking.
   */
  resolveTask: (id: string, payload: ReviewResolvePayload | 'APPROVE' | 'REJECT', comment?: string) => {
    const body: ReviewResolvePayload =
      typeof payload === 'string' ? { decision: payload, comment } : payload;
    return request<ReviewTask>(`/api/review-tasks/${encodeURIComponent(id)}`, {
      method: 'POST',
      body,
    });
  },
};
