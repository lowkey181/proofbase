import { request } from '../client';
import type { GlobalSearchResult } from '../types';

/** Cross-KB global search (documents by title + active chunks by content). */
export const globalApi = {
  search: (q: string, limit = 8) =>
    request<GlobalSearchResult>('/api/search/global', { query: { q, limit }, timeoutMs: 15_000 }),
};
