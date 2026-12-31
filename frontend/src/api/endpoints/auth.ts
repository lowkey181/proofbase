import { request } from '../client';
import type { AuthIdentity } from '../types';

/**
 * Session endpoints (GAP-01): POST /api/auth/login verifies username/password and issues an opaque server-side
 * session token; GET /api/auth/me resolves the current token; POST /api/auth/logout revokes it.
 */
export const authApi = {
  login: (username: string, password: string) =>
    request<AuthIdentity>('/api/auth/login', {
      method: 'POST',
      body: { username, password },
      skipUnauthorizedHandler: true,
      timeoutMs: 10_000,
    }),
  me: () => request<AuthIdentity>('/api/auth/me', { timeoutMs: 10_000 }),
  logout: () => request<{ loggedOut: boolean }>('/api/auth/logout', { method: 'POST', skipUnauthorizedHandler: true, timeoutMs: 10_000 }),
};
