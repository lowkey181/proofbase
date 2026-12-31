import { request } from '../client';
import type {
  AuditLog,
  AuditQuery,
  DeadLetter,
  DeadLetterBatchResult,
  DeadLetterDismissBatchResult,
  DeadLetterDismissResult,
  DeadLetterStats,
  IgnoreDiffBatchResult,
  IgnoreDiffResult,
  IndexHealth,
  PageParams,
  PageResult,
  PatrolRecord,
  RebuildIndexResult,
  ReconcileDiff,
  ReconcileRun,
  RepairDiffResult,
} from '../types';

export const opsApi = {
  // ---------- 对账 ----------
  startReconcile: (kbId?: string) =>
    request<{ runId: string; status: string }>('/api/reconcile', { method: 'POST', body: kbId ? { kbId } : {} }),
  repairDiff: (diffId: string) =>
    request<RepairDiffResult>(`/api/reconcile/diffs/${encodeURIComponent(diffId)}/repair`, { method: 'POST' }),
  ignoreDiff: (diffId: string, note?: string) =>
    request<IgnoreDiffResult>(`/api/reconcile/diffs/${encodeURIComponent(diffId)}/ignore`, {
      method: 'POST',
      body: note ? { note } : {},
    }),
  ignoreDiffBatch: (ids: string[], note?: string) =>
    request<IgnoreDiffBatchResult>('/api/reconcile/diffs/ignore-batch', { method: 'POST', body: { ids, note } }),
  listDiffs: (params: PageParams = {}) =>
    request<PageResult<ReconcileDiff>>('/api/reconcile/diffs', {
      query: { page: params.page ?? 0, size: params.size ?? 20 },
    }),
  listReconcileHistory: (params: PageParams = {}) =>
    request<PageResult<ReconcileRun>>('/api/reconcile/history', {
      query: { page: params.page ?? 0, size: params.size ?? 20 },
    }),
  listRunDiffs: (runId: string) =>
    request<ReconcileDiff[]>(`/api/reconcile/runs/${encodeURIComponent(runId)}/diffs`),

  // ---------- 死信 ----------
  listDeadLetters: (params: PageParams = {}) =>
    request<PageResult<DeadLetter>>('/api/dead-letters', {
      query: { page: params.page ?? 0, size: params.size ?? 20 },
    }),
  redriveDeadLetter: (id: string) =>
    request<Record<string, unknown>>(`/api/dead-letters/${encodeURIComponent(id)}/redrive`, { method: 'POST' }),
  deadLetterStats: () => request<DeadLetterStats>('/api/dead-letters/stats'),
  redriveDeadLettersBatch: (ids: string[]) =>
    request<DeadLetterBatchResult>('/api/dead-letters/redrive-batch', { method: 'POST', body: { ids } }),
  dismissDeadLetter: (id: string, note?: string) =>
    request<DeadLetterDismissResult>(`/api/dead-letters/${encodeURIComponent(id)}/dismiss`, {
      method: 'POST',
      body: note ? { note } : {},
    }),
  dismissDeadLettersBatch: (ids: string[], note?: string) =>
    request<DeadLetterDismissBatchResult>('/api/dead-letters/dismiss-batch', {
      method: 'POST',
      body: { ids, note },
    }),
  listPatrols: (limit = 20) => request<PatrolRecord[]>('/api/dead-letters/patrols', { query: { limit } }),
  patrol: () => request<PatrolRecord>('/api/dead-letters/patrol', { method: 'POST' }),

  // ---------- 索引健康 ----------
  indexHealth: () => request<IndexHealth>('/api/index/health'),
  rebuildIndex: (payload: { kbId?: string; documentId?: string; snapshotId?: string; store?: string }) =>
    request<RebuildIndexResult>('/api/index/rebuild', { method: 'POST', body: payload }),

  // ---------- 可观测性文本端点 ----------
  prometheusText: () => request<string>('/actuator/prometheus', { responseType: 'text', timeoutMs: 15_000 }),
  alertRulesText: () => request<string>('/api/observability/alerts/prometheus', { responseType: 'text', timeoutMs: 15_000 }),

  // ---------- 审计 ----------
  auditLogs: (query: AuditQuery = {}) =>
    request<PageResult<AuditLog>>('/api/audit-logs', {
      query: {
        docId: query.docId,
        changeType: query.changeType,
        operator: query.operator,
        from: query.from,
        to: query.to,
        traceId: query.traceId,
        page: query.page ?? 0,
        size: query.size ?? 20,
      },
    }),
};
