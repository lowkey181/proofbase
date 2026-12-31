import { request } from '../client';
import type { BuildTask, PageParams, PageResult, StartBuildResponse } from '../types';

export const buildsApi = {
  start: (kbId: string, mode: 'INCREMENTAL' | 'FULL' = 'INCREMENTAL') =>
    request<StartBuildResponse>('/api/builds', { method: 'POST', body: { kbId, mode } }),
  list: (params: PageParams & { kbId?: string; status?: string } = {}) =>
    request<PageResult<BuildTask>>('/api/builds', {
      query: {
        kbId: params.kbId,
        status: params.status,
        page: params.page ?? 0,
        size: params.size ?? 20,
      },
    }),
  get: (taskId: string) => request<BuildTask>(`/api/builds/${encodeURIComponent(taskId)}`),
  cancel: (taskId: string) =>
    request<BuildTask>(`/api/builds/${encodeURIComponent(taskId)}/cancel`, { method: 'POST' }),
  rerunStage: (taskId: string, stage: string) =>
    request<{ buildTaskId: string }>(`/api/builds/${encodeURIComponent(taskId)}/stages/${encodeURIComponent(stage)}/rerun`, {
      method: 'POST',
    }),
  resume: (taskId: string) =>
    request<{ buildTaskId: string; status: string }>(`/api/builds/${encodeURIComponent(taskId)}/resume`, {
      method: 'POST',
    }),
};
