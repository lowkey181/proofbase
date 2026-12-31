import { create } from 'zustand';
import type { BuildStage, Deployment } from '@/api/types';
import type { ChatMessage } from '@/features/chat/types';

/**
 * Client-only UI state (spec section 7): current knowledge base, theme, sidebar collapse, and volatile session
 * helpers (recent build tasks / eval runs / local conversation list) that the backend has no list endpoint for.
 * Server data is never copied here.
 */
const THEME_KEY = 'kb.theme';
const LOCAL_CONVERSATIONS_KEY = 'kb.localConversations';
const ACTIVE_CONVERSATIONS_KEY = 'kb.activeConversation';

export type ThemeMode = 'light' | 'dark';

export interface LocalConversation {
  id: string;
  title: string;
  createdAt: string;
  updatedAt: string;
  totalTokens: number;
  totalCost: number;
  turns: number;
  compressed?: boolean;
  /** Server-reported message count from GET /api/conversations (display only). */
  serverMessageCount?: number;
}

export type ConversationMessagesUpdater =
  | Record<string, ChatMessage[]>
  | ((prev: Record<string, ChatMessage[]>) => Record<string, ChatMessage[]>);

export interface RecentBuildRef {
  taskId: string;
  kbId: string;
  snapshotId: string | null;
  createdAt: string;
}

export interface RecentEvalRef {
  runId: string;
  kbId: string;
  snapshotId?: string;
  baselineRunId?: string;
  createdAt: string;
}

interface AppState {
  currentKbId: string | null;
  theme: ThemeMode;
  sidebarCollapsed: boolean;
  recentBuilds: RecentBuildRef[];
  recentEvals: RecentEvalRef[];
  conversations: Record<string, LocalConversation[]>;
  activeConversation: Record<string, string | null>;
  /** In-memory message cache per conversation id: survives route changes, rehydrated from the server on reload. */
  conversationMessages: Record<string, ChatMessage[]>;
  setConversationMessages: (updater: ConversationMessagesUpdater) => void;
  /** Session-local count of how often a chunk appeared in search candidates / chat citations (F-CHK-02). */
  chunkHits: Record<string, number>;
  recordChunkHits: (chunkIds: string[]) => void;
  setCurrentKb: (kbId: string | null) => void;
  setTheme: (theme: ThemeMode) => void;
  toggleTheme: () => void;
  hydrateTheme: () => void;
  toggleSidebar: () => void;
  addRecentBuild: (ref: RecentBuildRef) => void;
  updateRecentBuildSnapshot: (taskId: string, snapshotId: string | null) => void;
  addRecentEval: (ref: RecentEvalRef) => void;
  addConversation: (kbId: string, conversation: LocalConversation) => void;
  updateConversation: (kbId: string, id: string, patch: Partial<LocalConversation>) => void;
  renameConversation: (kbId: string, id: string, title: string) => void;
  removeConversation: (kbId: string, id: string) => void;
  replaceConversationId: (kbId: string, oldId: string, newId: string) => void;
  setActiveConversation: (kbId: string, id: string | null) => void;
}

function readStoredTheme(): ThemeMode | null {
  try {
    if (typeof localStorage === 'undefined') return null;
    const value = localStorage.getItem(THEME_KEY);
    return value === 'dark' || value === 'light' ? value : null;
  } catch {
    return null;
  }
}

function storeTheme(theme: ThemeMode): void {
  try {
    if (typeof localStorage !== 'undefined') localStorage.setItem(THEME_KEY, theme);
  } catch {
    // 忽略存储异常
  }
}

function readLocalConversations(): Record<string, LocalConversation[]> {
  try {
    if (typeof sessionStorage === 'undefined') return {};
    const raw = sessionStorage.getItem(LOCAL_CONVERSATIONS_KEY);
    if (!raw) return {};
    const parsed = JSON.parse(raw) as unknown;
    return parsed && typeof parsed === 'object' ? (parsed as Record<string, LocalConversation[]>) : {};
  } catch {
    return {};
  }
}

function writeLocalConversations(conversations: Record<string, LocalConversation[]>): void {
  try {
    if (typeof sessionStorage !== 'undefined') {
      sessionStorage.setItem(LOCAL_CONVERSATIONS_KEY, JSON.stringify(conversations));
    }
  } catch {
    // 忽略存储异常；内存状态照常工作
  }
}

function readActiveConversation(): Record<string, string | null> {
  try {
    if (typeof sessionStorage === 'undefined') return {};
    const raw = sessionStorage.getItem(ACTIVE_CONVERSATIONS_KEY);
    if (!raw) return {};
    const parsed = JSON.parse(raw) as unknown;
    return parsed && typeof parsed === 'object' ? (parsed as Record<string, string | null>) : {};
  } catch {
    return {};
  }
}

function writeActiveConversation(active: Record<string, string | null>): void {
  try {
    if (typeof sessionStorage !== 'undefined') {
      sessionStorage.setItem(ACTIVE_CONVERSATIONS_KEY, JSON.stringify(active));
    }
  } catch {
    // 忽略存储异常；内存状态照常工作
  }
}

export const useAppStore = create<AppState>((set, get) => ({
  currentKbId: null,
  theme: readStoredTheme() ?? 'light',
  sidebarCollapsed: false,
  recentBuilds: [],
  recentEvals: [],
  conversations: readLocalConversations(),
  activeConversation: readActiveConversation(),
  conversationMessages: {},
  setConversationMessages: (updater) =>
    set((s) => ({
      conversationMessages:
        typeof updater === 'function' ? updater(s.conversationMessages) : updater,
    })),
  chunkHits: {},
  recordChunkHits: (chunkIds) =>
    set((s) => {
      if (chunkIds.length === 0) return s;
      const next = { ...s.chunkHits };
      for (const id of chunkIds) next[id] = (next[id] || 0) + 1;
      return { chunkHits: next };
    }),

  setCurrentKb: (kbId) => set({ currentKbId: kbId }),
  setTheme: (theme) => {
    storeTheme(theme);
    set({ theme });
  },
  toggleTheme: () => {
    const next: ThemeMode = get().theme === 'light' ? 'dark' : 'light';
    storeTheme(next);
    set({ theme: next });
  },
  hydrateTheme: () => {
    const stored = readStoredTheme();
    if (stored) set({ theme: stored });
  },
  toggleSidebar: () => set((s) => ({ sidebarCollapsed: !s.sidebarCollapsed })),

  addRecentBuild: (ref) =>
    set((s) => ({
      recentBuilds: [ref, ...s.recentBuilds.filter((b) => b.taskId !== ref.taskId)].slice(0, 30),
    })),
  updateRecentBuildSnapshot: (taskId, snapshotId) =>
    set((s) => ({
      recentBuilds: s.recentBuilds.map((b) => (b.taskId === taskId ? { ...b, snapshotId } : b)),
    })),
  addRecentEval: (ref) =>
    set((s) => ({
      recentEvals: [ref, ...s.recentEvals.filter((e) => e.runId !== ref.runId)].slice(0, 20),
    })),

  addConversation: (kbId, conversation) =>
    set((s) => ({
      conversations: { ...s.conversations, [kbId]: [conversation, ...(s.conversations[kbId] || [])] },
      activeConversation: { ...s.activeConversation, [kbId]: conversation.id },
    })),
  updateConversation: (kbId, id, patch) =>
    set((s) => ({
      conversations: {
        ...s.conversations,
        [kbId]: (s.conversations[kbId] || []).map((c) => (c.id === id ? { ...c, ...patch, updatedAt: new Date().toISOString() } : c)),
      },
    })),
  renameConversation: (kbId, id, title) =>
    set((s) => ({
      conversations: {
        ...s.conversations,
        [kbId]: (s.conversations[kbId] || []).map((c) => (c.id === id ? { ...c, title } : c)),
      },
    })),
  removeConversation: (kbId, id) =>
    set((s) => {
      const remaining = (s.conversations[kbId] || []).filter((c) => c.id !== id);
      const active = s.activeConversation[kbId] === id ? null : s.activeConversation[kbId];
      return { conversations: { ...s.conversations, [kbId]: remaining }, activeConversation: { ...s.activeConversation, [kbId]: active } };
    }),
  replaceConversationId: (kbId, oldId, newId) =>
    set((s) => ({
      conversations: {
        ...s.conversations,
        [kbId]: (s.conversations[kbId] || []).map((c) => (c.id === oldId ? { ...c, id: newId } : c)),
      },
      activeConversation: {
        ...s.activeConversation,
        [kbId]: s.activeConversation[kbId] === oldId ? newId : s.activeConversation[kbId],
      },
    })),
  setActiveConversation: (kbId, id) =>
    set((s) => ({ activeConversation: { ...s.activeConversation, [kbId]: id } })),
}));

/** Used by the build page to remember stage timings between polls. */
export type StageTiming = Partial<Record<BuildStage, number>>;

/** Returns the deployment that currently serves traffic (ACTIVE) from a deployment list. */
export function findActiveDeployment(deployments: Deployment[]): Deployment | undefined {
  return deployments.find((d) => d.status === 'ACTIVE');
}

/** Returns the graying deployment, if any. */
export function findGrayingDeployment(deployments: Deployment[]): Deployment | undefined {
  return deployments.find((d) => d.status === 'GRAYING');
}


// 当前标签页内刷新时保留本地会话元数据（标题/计数/待定会话）。
if (typeof window !== 'undefined') {
  useAppStore.subscribe((state, prev) => {
    if (state.conversations !== prev.conversations) {
      writeLocalConversations(state.conversations);
    }
    if (state.activeConversation !== prev.activeConversation) {
      writeActiveConversation(state.activeConversation);
    }
  });
}
