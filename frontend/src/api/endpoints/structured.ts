import { request } from '../client';
import type { StructuredQueryRequest, StructuredQueryResponse, StructuredTable } from '../types';

/** D-15 structured query (whitelisted fields only; raw SQL keys are rejected by the backend). */
export const structuredApi = {
  tables: (kbId: string) => request<StructuredTable[]>('/api/structured-query/tables', { query: { kbId } }),
  query: (body: StructuredQueryRequest) =>
    request<StructuredQueryResponse>('/api/structured-query', { method: 'POST', body }),
};
