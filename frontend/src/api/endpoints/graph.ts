import { request } from '../client';
import type {
  EntityRecord,
  ExpandResponse,
  GraphPathResponse,
  GraphQuality,
  GraphQualityAnnotateResult,
  GraphQualityAnnotation,
  GraphMergeRecord,
  GraphOverview,
  GraphQualityResult,
  GraphQualitySamples,
  GraphRelationDetail,
  GraphRelationSummary,
  NeighborsResponse,
  PageParams,
  PageResult,
} from '../types';

/**
 * GAP-05: the backend exposes GET /api/graph/entities, /entities/{id}/neighbors, /entities/{id}/expand?hops=
 * (instead of POST /api/graph/traverse), /path and /quality.
 */
export const graphApi = {
  entities: (kbId: string) => request<EntityRecord[]>('/api/graph/entities', { query: { kbId } }),
  neighbors: (kbId: string, entityId: string) =>
    request<NeighborsResponse>(`/api/graph/entities/${encodeURIComponent(entityId)}/neighbors`, { query: { kbId } }),
  expand: (kbId: string, entityId: string, hops: number) =>
    request<ExpandResponse>(`/api/graph/entities/${encodeURIComponent(entityId)}/expand`, { query: { kbId, hops } }),
  path: (kbId: string, from: string, to: string) =>
    request<GraphPathResponse>('/api/graph/path', { query: { kbId, from, to } }),
  quality: (kbId: string, sampleSize?: number) =>
    request<GraphQuality>('/api/graph/quality', { query: { kbId, sampleSize } }),
  qualityResult: (kbId: string, sampleSize?: number) =>
    request<GraphQualityResult>('/api/graph/quality', { query: { kbId, sampleSize } }),
  qualitySamples: (kbId: string, sampleSize?: number) =>
    request<GraphQualitySamples>('/api/graph/quality/samples', { query: { kbId, sampleSize } }),
  annotateQuality: (kbId: string, annotations: GraphQualityAnnotation[]) =>
    request<GraphQualityAnnotateResult>('/api/graph/quality/annotations', {
      method: 'POST',
      query: { kbId },
      body: { annotations },
    }),
  overview: (kbId: string, maxNodes?: number, maxEdges?: number) =>
    request<GraphOverview>('/api/graph/overview', { query: { kbId, maxNodes, maxEdges } }),
  relations: (kbId: string, params: PageParams & { q?: string; type?: string; reviewStatus?: string } = {}) =>
    request<PageResult<GraphRelationSummary>>('/api/graph/relations', {
      query: {
        kbId,
        q: params.q,
        type: params.type,
        reviewStatus: params.reviewStatus,
        page: params.page ?? 0,
        size: params.size ?? 20,
      },
    }),
  relation: (id: string) => request<GraphRelationDetail>(`/api/graph/relations/${encodeURIComponent(id)}`),
  merges: (kbId: string) => request<GraphMergeRecord[]>('/api/graph/merges', { query: { kbId } }),
  rollbackMerge: (mergeId: string) =>
    request<Record<string, unknown>>(`/api/graph/merges/${encodeURIComponent(mergeId)}/rollback`, { method: 'POST' }),
};
