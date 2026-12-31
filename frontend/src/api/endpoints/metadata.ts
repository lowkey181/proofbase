import { request } from '../client';
import type { AuthIdentity } from '../types';

/** Backend metadata endpoints (GET /api/dictionaries and GET /api/capabilities). */
export const metadataApi = {
  dictionaries: () => request<Record<string, string[]>>('/api/dictionaries'),
  capabilities: () => request<AuthIdentity>('/api/capabilities'),
};
