import { request } from '../client';
import type {
  PageParams,
  PageResult,
  SnapshotEvalResult,
  SnapshotPurgeResult,
  SnapshotRecord,
} from '../types';

export const snapshotsApi = {
  list: (kbId: string, params: PageParams = {}) =>
    request<PageResult<SnapshotRecord>>(`/api/kbs/${encodeURIComponent(kbId)}/snapshots`, {
      query: { page: params.page ?? 0, size: params.size ?? 20 },
    }),
  evalResult: (snapshotId: string) =>
    request<SnapshotEvalResult>(`/api/snapshots/${encodeURIComponent(snapshotId)}/eval`),
  purge: (snapshotId: string) =>
    request<SnapshotPurgeResult>(`/api/snapshots/${encodeURIComponent(snapshotId)}/purge`, { method: 'POST' }),
};
