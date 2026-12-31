import { request } from '../client';
import type { Chunk, ChunkDetail, ChunkStats } from '../types';

export const chunksApi = {
  listByDocument: (docId: string) => request<Chunk[]>(`/api/documents/${encodeURIComponent(docId)}/chunks`),
  get: (chunkId: string) => request<ChunkDetail>(`/api/chunks/${encodeURIComponent(chunkId)}`),
  stats: (chunkId: string) => request<ChunkStats>(`/api/chunks/${encodeURIComponent(chunkId)}/stats`),
  /** Fetches the chunk list once and returns the requested chunk (undefined when it is not in the active revision). */
  findChunk: async (docId: string, chunkId: string): Promise<{ chunk: Chunk | undefined; chunks: Chunk[] }> => {
    const chunks = await request<Chunk[]>(`/api/documents/${encodeURIComponent(docId)}/chunks`);
    return { chunk: chunks.find((c) => c.id === chunkId), chunks };
  },
};
