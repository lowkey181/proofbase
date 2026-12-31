import { request } from '../client';
import type { AssembledItem, SearchOutcome, SearchRequest, StageEntry, TraceReplay } from '../types';

export const searchApi = {
  search: (body: SearchRequest) => request<SearchOutcome>('/api/search', { method: 'POST', body }),
  trace: (traceId: string) => request<TraceReplay>(`/api/traces/${encodeURIComponent(traceId)}`),
  traceContext: (traceId: string) =>
    request<{ items?: AssembledItem[]; dropped?: Array<Record<string, unknown>>; totalTokens?: number }>(
      `/api/traces/${encodeURIComponent(traceId)}/context`,
    ),
  tracePrompt: (traceId: string) =>
    request<{ system?: string; user?: string }>(`/api/traces/${encodeURIComponent(traceId)}/prompt`),
};

/** Extracts the stage timeline from a SearchOutcome or a TraceReplay payload. */
export function stagesFromOutcome(outcome: Pick<SearchOutcome, 'stages'>): StageEntry[] {
  return Array.isArray(outcome.stages) ? outcome.stages : [];
}

export function stagesFromTrace(trace: TraceReplay | undefined | null): StageEntry[] {
  const stages = trace?.stages?.stages;
  return Array.isArray(stages) ? stages : [];
}
