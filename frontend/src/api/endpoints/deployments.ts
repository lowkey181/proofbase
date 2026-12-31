import { request } from '../client';
import type { Deployment, DualRunCoverage, GrayThresholds, PublishPayload } from '../types';

export const deploymentsApi = {
  publish: (payload: PublishPayload) => request<Deployment>('/api/deployments', { method: 'POST', body: payload }),
  rollback: (id: string, targetSnapshotId?: string) =>
    request<Deployment>(`/api/deployments/${encodeURIComponent(id)}/rollback`, {
      method: 'POST',
      body: targetSnapshotId ? { targetSnapshotId } : {},
    }),
  setGray: (id: string, grayRatio: number, dualRun?: boolean) =>
    request<Deployment>(`/api/deployments/${encodeURIComponent(id)}/gray`, {
      method: 'PUT',
      body: { grayRatio, dualRun },
    }),
  pause: (id: string) => request<Deployment>(`/api/deployments/${encodeURIComponent(id)}/pause`, { method: 'POST' }),
  resume: (id: string) => request<Deployment>(`/api/deployments/${encodeURIComponent(id)}/resume`, { method: 'POST' }),
  promote: (id: string) =>
    request<Deployment>(`/api/deployments/${encodeURIComponent(id)}/promote`, { method: 'POST' }),
  dualRunCoverage: (kbId: string) =>
    request<DualRunCoverage>('/api/deployments/dual-run-coverage', { query: { kbId } }),
  grayThresholds: () => request<GrayThresholds>('/api/deployments/gray-thresholds'),
};
