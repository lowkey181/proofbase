/**
 * Query key convention (spec section 7): [resource, kbId, filters, page].
 * Filters are always serialisable plain values, never object references.
 */
import type { AuditQuery, PageParams } from '@/api/types';
import { filtersKey } from './filters';

export const queryKeys = {
  session: () => ['session'] as const,
  kbs: (params?: { keyword?: string; page?: number; size?: number }) =>
    ['kbs', null, filtersKey({ keyword: params?.keyword ?? '' }), { page: params?.page ?? 0, size: params?.size ?? 20 }] as const,
  deletedKbs: () => ['deleted-kbs', null, null, null] as const,
  kbDocumentCounts: () => ['kb-document-counts', null, null, null] as const,
  kb: (kbId: string) => ['kb', kbId] as const,
  documents: (kbId: string, filters?: Record<string, unknown>, page?: PageParams) =>
    ['documents', kbId, filtersKey(filters), { page: page?.page ?? 0, size: page?.size ?? 20 }] as const,
  document: (docId: string) => ['document', docId] as const,
  documentRevisions: (docId: string, page?: PageParams) =>
    ['document-revisions', docId, null, { page: page?.page ?? 0, size: page?.size ?? 20 }] as const,
  chunks: (docId: string, filters?: Record<string, unknown>) =>
    ['chunks', docId, filtersKey(filters), null] as const,
  builds: (kbId: string) => ['builds', kbId, null, null] as const,
  buildsList: (kbId: string, filters?: Record<string, unknown>, page?: PageParams) =>
    ['builds', kbId, filtersKey(filters), { page: page?.page ?? 0, size: page?.size ?? 20 }] as const,
  build: (taskId: string) => ['build', taskId, null, null] as const,
  snapshots: (kbId: string, page?: PageParams) =>
    ['snapshots', kbId, null, { page: page?.page ?? 0, size: page?.size ?? 20 }] as const,
  snapshotEval: (snapshotId: string) => ['snapshot-eval', snapshotId, null, null] as const,
  deployments: (kbId: string, page?: PageParams) =>
    ['deployments', kbId, null, { page: page?.page ?? 0, size: page?.size ?? 20 }] as const,
  dualRun: (kbId: string) => ['dual-run', kbId, null, null] as const,
  search: (kbId: string, filters?: Record<string, unknown>, topK?: number) =>
    ['search', kbId, filtersKey({ ...filters, topK: topK ?? null }), null] as const,
  trace: (traceId: string) => ['trace', traceId, null, null] as const,
  conversation: (id: string) => ['conversation', id, null, null] as const,
  evalQuestions: (kbId?: string | null, version?: string, page?: PageParams) =>
    ['eval-questions', kbId ?? null, filtersKey({ version: version ?? '' }), { page: page?.page ?? 0, size: page?.size ?? 20 }] as const,
  evalOutline: (kbId: string) => ['eval-outline', kbId, null, null] as const,
  evalRuns: (kbId: string, page?: PageParams) =>
    ['eval-runs', kbId, null, { page: page?.page ?? 0, size: page?.size ?? 20 }] as const,
  evalRun: (runId: string) => ['eval-run', runId, null, null] as const,
  evalReport: (runId: string) => ['eval-report', runId, null, null] as const,
  failedSamples: (params?: PageParams & { kbId?: string }) =>
    ['failed-samples', params?.kbId ?? null, null, { page: params?.page ?? 0, size: params?.size ?? 20 }] as const,
  graphEntities: (kbId: string) => ['graph-entities', kbId, null, null] as const,
  graphNeighbors: (kbId: string, entityId: string) => ['graph-neighbors', kbId, filtersKey({ entityId }), null] as const,
  graphExpand: (kbId: string, entityId: string, hops: number) =>
    ['graph-expand', kbId, filtersKey({ entityId, hops }), null] as const,
  graphPath: (kbId: string, from: string, to: string) =>
    ['graph-path', kbId, filtersKey({ from, to }), null] as const,
  graphOverview: (kbId: string, maxNodes?: number) => ['graph-overview', kbId, filtersKey({ maxNodes: maxNodes ?? 300 }), null] as const,
  graphMerges: (kbId: string) => ['graph-merges', kbId, null, null] as const,
  graphQuality: (kbId: string) => ['graph-quality', kbId, null, null] as const,
  graphQualitySamples: (kbId: string) => ['graph-quality-samples', kbId, null, null] as const,
  graphRelations: (kbId: string, filters?: Record<string, unknown>, page?: PageParams) =>
    ['graph-relations', kbId, filtersKey(filters), { page: page?.page ?? 0, size: page?.size ?? 20 }] as const,
  graphRelation: (relationId: string) => ['graph-relation', relationId, null, null] as const,
  conversations: (kbId: string, page?: PageParams) =>
    ['conversations', kbId, null, { page: page?.page ?? 0, size: page?.size ?? 20 }] as const,
  kbMembers: (kbId: string) => ['kb-members', kbId, null, null] as const,
  chunkDetail: (chunkId: string) => ['chunk-detail', chunkId, null, null] as const,
  chunkStats: (chunkId: string) => ['chunk-stats', chunkId, null, null] as const,
  reviewTasks: (filters?: Record<string, unknown>, page?: PageParams) =>
    ['review-tasks', null, filtersKey(filters), { page: page?.page ?? 0, size: page?.size ?? 20 }] as const,
  deadLetters: (page?: PageParams) =>
    ['dead-letters', null, null, { page: page?.page ?? 0, size: page?.size ?? 20 }] as const,
  deadLetterStats: () => ['dead-letter-stats', null, null, null] as const,
  deadLetterPatrols: () => ['dead-letter-patrols', null, null, null] as const,
  reconcileDiffs: (page?: PageParams) =>
    ['reconcile-diffs', null, null, { page: page?.page ?? 0, size: page?.size ?? 20 }] as const,
  reconcileHistory: (page?: PageParams) =>
    ['reconcile-history', null, null, { page: page?.page ?? 0, size: page?.size ?? 20 }] as const,
  indexHealth: () => ['index-health', null, null, null] as const,
  auditLogs: (filters?: AuditQuery, page?: PageParams) =>
    ['audit-logs', null, filtersKey(filters as Record<string, unknown>), { page: page?.page ?? 0, size: page?.size ?? 20 }] as const,
  globalSearch: (q: string) => ['global-search', null, filtersKey({ q }), null] as const,
  structuredTables: (kbId: string) => ['structured-tables', kbId, null, null] as const,
  grayThresholds: () => ['gray-thresholds', null, null, null] as const,
  metrics: () => ['metrics', null, null, null] as const,
  metricsSummary: (kbId?: string) => ['metrics-summary', kbId ?? null, null, null] as const,
  metricsTimeseries: (metric: string, kbId: string | undefined, minutes: number, bucketSeconds: number) =>
    ['metrics-timeseries', kbId ?? null, filtersKey({ metric, minutes, bucketSeconds }), null] as const,
  alertRules: () => ['alert-rules', null, null, null] as const,
} as const;

/** Resource name list used for invalidation after mutations (spec section 7). */
export const INVALIDATION = {
  afterBuild: ['builds', 'deployments', 'documents', 'chunks'],
  afterPublish: ['deployments', 'search', 'conversation', 'metrics', 'dual-run'],
  afterEval: ['eval-run', 'eval-report', 'eval-questions', 'failed-samples'],
  afterReview: ['review-tasks', 'dead-letters', 'reconcile-diffs'],
} as const;
