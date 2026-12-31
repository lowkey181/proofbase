import { create } from 'zustand';
import type { Capability } from '@/api/dictionaries';
import { capabilitiesForRoles } from '@/api/dictionaries';
import type { SessionUser } from '@/api/types';

/**
 * Session store (F-AUTH-02): opaque session token issued by POST /api/auth/login plus the resolved identity and
 * server capability list. The session lives in memory and is mirrored to sessionStorage so a page refresh keeps
 * the session while a new tab does not. No business data is persisted here.
 */
const SESSION_STORAGE_KEY = 'kb.session';

export interface SessionState {
  user: SessionUser | null;
  token: string | null;
  capabilities: Capability[];
  login: (user: SessionUser, options?: { token?: string; capabilities?: Capability[] }) => void;
  setCapabilities: (capabilities: Capability[]) => void;
  logout: () => void;
  hydrate: () => void;
  hasCapability: (capability: Capability) => boolean;
}

interface StoredSession {
  user: SessionUser | null;
  token: string | null;
  capabilities?: Capability[];
}

function normalizeUser(parsed: Partial<SessionUser> | null | undefined): SessionUser | null {
  if (!parsed || !parsed.userId) return null;
  return {
    userId: parsed.userId,
    roles: Array.isArray(parsed.roles) ? parsed.roles.map(String) : [],
    displayName: parsed.displayName,
  };
}

function readStoredSession(): StoredSession {
  try {
    if (typeof sessionStorage === 'undefined') return { user: null, token: null };
    const raw = sessionStorage.getItem(SESSION_STORAGE_KEY);
    if (!raw) return { user: null, token: null };
    const parsed = JSON.parse(raw) as Partial<StoredSession> & Partial<SessionUser>;
    // 旧版本把用户字段平铺在顶层。
    const user = normalizeUser(parsed.user ?? (parsed.userId ? (parsed as Partial<SessionUser>) : null));
    const token = typeof parsed.token === 'string' && parsed.token ? parsed.token : null;
    const capabilities = Array.isArray(parsed.capabilities) ? parsed.capabilities.map(String) as Capability[] : undefined;
    return { user, token, capabilities };
  } catch {
    return { user: null, token: null };
  }
}

function writeStoredSession(user: SessionUser | null, token: string | null, capabilities: Capability[]): void {
  try {
    if (typeof sessionStorage === 'undefined') return;
    if (user) {
      sessionStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify({ user, token, capabilities }));
    } else {
      sessionStorage.removeItem(SESSION_STORAGE_KEY);
    }
  } catch {
    // 存储可能不可用（隐私模式），内存中的会话仍然有效
  }
}

const initialSession = readStoredSession();

export const useSessionStore = create<SessionState>((set, get) => ({
  user: initialSession.user,
  token: initialSession.token,
  capabilities: initialSession.capabilities ?? (initialSession.user ? capabilitiesForRoles(initialSession.user.roles) : []),
  login: (user, options) => {
    const token = options?.token ?? null;
    const capabilities = options?.capabilities ?? capabilitiesForRoles(user.roles);
    writeStoredSession(user, token, capabilities);
    set({ user, token, capabilities });
  },
  setCapabilities: (capabilities) => {
    const { user, token } = get();
    writeStoredSession(user, token, capabilities);
    set({ capabilities });
  },
  logout: () => {
    writeStoredSession(null, null, []);
    set({ user: null, token: null, capabilities: [] });
  },
  hydrate: () => {
    const stored = readStoredSession();
    if (stored.user) {
      set({
        user: stored.user,
        token: stored.token,
        capabilities: stored.capabilities ?? capabilitiesForRoles(stored.user.roles),
      });
    }
  },
  hasCapability: (capability) => get().capabilities.includes(capability),
}));

/** Non-reactive accessor used by the API client (avoids React hook rules outside components). */
export function getSessionUser(): SessionUser | null {
  return useSessionStore.getState().user;
}

export function getSessionToken(): string | null {
  return useSessionStore.getState().token;
}
