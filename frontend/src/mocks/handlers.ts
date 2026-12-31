import { http, HttpResponse, delay } from 'msw';
import { newTraceId } from '@/utils/id';
import type {
  AuditLog,
  BuildTask,
  Citation,
  Chunk,
  Deployment,
  DocumentRecord,
  DocumentRevision,
  EvalQuestion,
  EvalRun,
  FailedSample,
  Kb,
  ReviewTask,
  TraceReplay,
  UploadResult,
} from '@/api/types';
import {
  MOCK_IDS,
  buildChunks,
  buildEvalReport,
  findChunk,
  makeRate,
  nextId,
  state,
  toCitation,
  type MockConversation,
  type MockRelation,
} from './db';

const ok = <T>(data: T, traceId?: string) => HttpResponse.json({ code: 'OK', message: 'success', data, traceId: traceId ?? newTraceId() });
const fail = (status: number, code: string, message: string) =>
  HttpResponse.json({ code, message, data: null, traceId: newTraceId() }, { status });

const MOCK_USERS: Record<string, string[]> = {
  alice: ['admin', 'editor'],
  bob: ['editor'],
  carol: ['viewer'],
  ops: ['ops'],
};

function bearerToken(request: Request): string | null {
  const auth = request.headers.get('Authorization') ?? '';
  const match = /^Bearer\s+(.+)$/i.exec(auth.trim());
  if (match && match[1].trim()) return match[1].trim();
  const session = request.headers.get('X-Session-Token');
  return session && session.trim() ? session.trim() : null;
}

function actorOf(request: Request): string | null {
  const token = bearerToken(request);
  if (!token || !token.startsWith('mock-token-')) return null;
  const user = token.slice('mock-token-'.length);
  return MOCK_USERS[user] ? user : null;
}

function rolesOf(request: Request): string[] {
  const user = actorOf(request);
  return user ? [...MOCK_USERS[user]] : [];
}

function canReadKb(kb: Kb, user: string, roles: string[]): boolean {
  if (kb.ownerId === user) return true;
  return kb.acl.some((e) => (e.principalType === 'USER' && e.principalId === user) || (e.principalType === 'ROLE' && roles.includes(e.principalId.toLowerCase())));
}

function kbMembers(kb: Kb) {
  const entries = [...kb.acl];
  if (!entries.some((e) => e.principalType === 'USER' && e.principalId === kb.ownerId)) {
    entries.unshift({ principalType: 'USER', principalId: kb.ownerId, permission: 'ADMIN' });
  }
  return entries.map((e) => ({
    principalType: e.principalType,
    principalId: e.principalId,
    permission: e.permission,
    owner: e.principalType === 'USER' && e.principalId === kb.ownerId,
  }));
}

/** Mirrors backend com.example.kb.security.Capabilities.of(actor). */
function mockCapabilities(roles: string[]): string[] {
  const lower = roles.map((r) => r.toLowerCase());
  if (lower.includes('admin') || lower.includes('administrator')) {
    return ['kb:read', 'kb:write', 'kb:admin', 'document:write', 'build:write', 'deploy:write', 'eval:read', 'eval:write', 'graph:read', 'graph:write', 'ops:read', 'ops:write', 'audit:read'];
  }
  if (lower.includes('ops')) {
    return ['kb:read', 'eval:read', 'graph:read', 'ops:read', 'ops:write', 'audit:read'];
  }
  if (lower.includes('editor') || lower.includes('writer')) {
    return ['kb:read', 'kb:write', 'document:write', 'build:write', 'deploy:write', 'eval:read', 'eval:write', 'graph:read', 'graph:write'];
  }
  if (lower.includes('viewer') || lower.includes('reader')) {
    return ['kb:read', 'eval:read', 'graph:read'];
  }
  return ['kb:read', 'eval:read', 'graph:read'];
}

function paginate<T>(items: T[], url: URL, defaultSize = 20) {
  const page = Math.max(0, Number(url.searchParams.get('page') ?? 0));
  const sizeRaw = Number(url.searchParams.get('size') ?? defaultSize);
  const size = Math.max(1, Math.min(100, Number.isFinite(sizeRaw) ? sizeRaw : defaultSize));
  return { items: items.slice(page * size, page * size + size), page, size, total: items.length };
}

function audit(request: Request, docId: string | null, changeType: string, detail: Record<string, unknown>, result: 'SUCCESS' | 'FAILED' = 'SUCCESS', error?: string) {
  const entry: AuditLog = {
    id: nextId('audit'),
    doc_id: docId,
    change_type: changeType,
    timestamp: new Date().toISOString(),
    operator: actorOf(request) ?? 'anonymous',
    result,
    error_message: error ?? null,
    trace_id: request.headers.get('X-Trace-Id') || newTraceId(),
    detail: JSON.stringify(detail),
  };
  state.auditLogs.unshift(entry);
  return entry;
}

// ---------- 检索辅助 ----------

function queryTerms(query: string): string[] {
  const cleaned = query.replace(/[\s，。？！、；：,.?!;:（）()【】[\]"'“”]/g, ' ').trim();
  const terms = new Set<string>();
  const alnum = cleaned.match(/[A-Za-z0-9_-]{2,}/g) ?? [];
  alnum.forEach((t) => terms.add(t.toLowerCase()));
  for (const seg of cleaned.split(/\s+/)) {
    for (let i = 0; i < seg.length - 1; i++) terms.add(seg.slice(i, i + 2));
  }
  return Array.from(terms);
}

interface RetrievedChunk {
  chunk: (typeof state.chunks)[string][number];
  doc: DocumentRecord;
  score: number;
}

function retrieve(kbId: string, query: string, topK: number): RetrievedChunk[] {
  const terms = queryTerms(query);
  const out: RetrievedChunk[] = [];
  for (const doc of state.documents.filter((d) => d.kbId === kbId)) {
    for (const chunk of state.chunks[doc.id] ?? []) {
      const lower = chunk.content.toLowerCase();
      let score = 0;
      for (const t of terms) if (lower.includes(t)) score += 1;
      if (score > 0) out.push({ chunk, doc, score: score / Math.max(1, terms.length) });
    }
  }
  out.sort((a, b) => b.score - a.score || a.chunk.ordinal - b.chunk.ordinal);
  return out.slice(0, Math.max(1, topK));
}

function makeSearchOutcome(kbId: string, query: string, topK: number) {
  const traceId = newTraceId();
  const hits = retrieve(kbId, query, Math.max(topK, 5));
  const paths = ['bm25', 'dense', 'graph'];
  const candidates = hits.map((h, i) => ({
    chunkId: h.chunk.id,
    documentId: h.doc.id,
    revisionId: h.chunk.revisionId,
    kbId,
    content: h.chunk.content,
    sectionPath: h.chunk.sectionPath,
    pageNo: h.chunk.pageNo,
    parentChunkId: null,
    strategyVersion: h.chunk.strategyVersion,
    embeddingVersion: h.chunk.embeddingVersion,
    ordinal: h.chunk.ordinal,
    path: paths[i % paths.length],
    pathScore: Number(h.score.toFixed(4)),
    pathRank: i + 1,
    fusedScore: Number((1 / (60 + i + 1) + (i === 0 ? 1 / 62 : 0)).toFixed(6)),
    rerankScore: Number(h.score.toFixed(4)),
    finalRank: i + 1,
    exactMatch: false,
    title: h.doc.title,
  }));
  const assembled = hits.slice(0, topK).map((h, i) => ({
    citationNo: i + 1,
    chunkId: h.chunk.id,
    docId: h.doc.id,
    title: h.doc.title,
    pageNo: h.chunk.pageNo,
    sectionPath: h.chunk.sectionPath,
    content: h.chunk.content,
    quote: h.chunk.content.slice(0, 80),
    score: Number(h.score.toFixed(4)),
    exactMatch: false,
    truncated: false,
    parentChunkId: null,
    matchedChunkId: h.chunk.id,
  }));
  const stages = [
    { stage: 'routing', degraded: false, durationMs: 0 },
    { stage: 'rewrite', rewritten: false, hyde: false, retrievalQuery: query, durationMs: 1 },
    { stage: 'bm25', candidates: hits.length, shortlisted: hits.length, durationMs: 3, degraded: false },
    { stage: 'dense', candidates: Math.min(hits.length + 1, 5), shortlisted: Math.min(hits.length + 1, 5), durationMs: 4, degraded: false },
    { stage: 'graph', candidates: 0, shortlisted: 0, durationMs: 2, degraded: false },
    { stage: 'fusion', inputCandidates: hits.length * 2, fusedCandidates: hits.length, exactMatch: false, shortlisted: hits.length, durationMs: 1 },
    {
      stage: 'rerank',
      model: 'local-rerank@1',
      inputCount: hits.length,
      outputCount: Math.min(hits.length, topK),
      degraded: false,
      durationMs: 5,
      rankChanges: candidates.slice(0, topK).map((c, i) => ({ chunkId: c.chunkId, before: i + 1, after: i + 1, fusedScore: c.fusedScore, rerankScore: c.rerankScore, exactMatch: false, pinned: false })),
    },
    { stage: 'assemble', totalTokens: assembled.reduce((sum, a) => sum + Math.round(a.content.length / 1.6), 0), durationMs: 1 },
  ];
  const outcome = {
    traceId,
    kbId,
    query,
    intent: /依赖|关系|包含|导致/.test(query) ? 'RELATIONAL' : /[A-Z_]{3,}\d*|\d{4}/.test(query) ? 'KEYWORD' : 'SEMANTIC',
    exactMatch: false,
    degraded: false,
    failedPaths: [] as string[],
    candidates,
    assembled,
    dropped: [] as Array<Record<string, unknown>>,
    stages,
    routing: { primarySnapshotId: state.deployments.find((d) => d.kbId === kbId && d.status === 'ACTIVE')?.snapshotId ?? MOCK_IDS.snapshot, dualRun: false },
    totalTokens: assembled.reduce((sum, a) => sum + Math.round(a.content.length / 1.6), 0),
    retrievalQuery: query,
    modelNames: ['local-hash-embed@1', 'local-rerank@1'],
    retrievalLatencyMs: 16,
    cached: false,
  };
  return outcome;
}

function storeTrace(outcome: ReturnType<typeof makeSearchOutcome>, answer: Record<string, unknown> | null, citedIds: string[], prompt: { system: string; user: string } | null): TraceReplay {
  const trace: TraceReplay = {
    traceId: outcome.traceId,
    kbId: outcome.kbId,
    actorId: 'alice',
    query: outcome.query,
    intent: outcome.intent as TraceReplay['intent'],
    stages: { stages: outcome.stages as TraceReplay['stages'] extends infer S ? (S extends { stages?: infer X } ? X : never) : never, context: { items: outcome.assembled as never, dropped: [], totalTokens: outcome.totalTokens }, routing: outcome.routing, failedPaths: [], retrievalQuery: outcome.query },
    prompt,
    answer,
    citedChunkIds: citedIds,
    modelNames: outcome.modelNames,
    promptTokens: 420,
    completionTokens: 64,
    cost: 0.004,
    latencyMs: 28,
    firstTokenMs: 12,
    degraded: false,
    exactMatch: false,
    createdAt: new Date().toISOString(),
  };
  state.traces[outcome.traceId] = trace;
  return trace;
}

// ---------- 处理函数 ----------

const mockNormText = (v: unknown) => String(v ?? '').toLowerCase().replace(/[^\p{L}\p{N}]/gu, '');
const mockLeafChunks = (docId: string): Chunk[] => {
  const all = state.chunks[docId] ?? [];
  const parents = new Set(all.map((c) => c.parentChunkId).filter((v): v is string => Boolean(v)));
  return all.filter((c) => !parents.has(c.id));
};
const mockDocTitle = (docId: string) => state.documents.find((d) => d.id === docId)?.title ?? docId;
const mockPreviewQuestion = (body: Record<string, unknown>, existing: EvalQuestion[]) => {
  const query = String(body.query ?? '').trim();
  const docs = Array.isArray(body.expectedDocIds)
    ? body.expectedDocIds.map(String)
    : Array.isArray(body.expected_doc_ids)
      ? (body.expected_doc_ids as unknown[]).map(String)
      : [];
  const chunkIds = Array.isArray(body.expectedChunkIds)
    ? body.expectedChunkIds.map(String)
    : Array.isArray(body.expected_chunk_ids)
      ? (body.expected_chunk_ids as unknown[]).map(String)
      : [];
  const snippet = String(body.expectedSnippet ?? body.expected_snippet ?? '').trim();
  const snippetNorm = mockNormText(snippet);
  const expectedChunks = docs.flatMap((docId) => mockLeafChunks(docId));
  let resolved: Chunk[] = [];
  if (snippetNorm) resolved = expectedChunks.filter((c) => mockNormText(c.content).includes(snippetNorm));
  else resolved = expectedChunks.filter((c) => chunkIds.includes(c.id));
  if (!snippetNorm && resolved.length === 0 && chunkIds.length > 0) {
    resolved = Object.values(state.chunks).flat().filter((c) => chunkIds.includes(c.id));
  }
  const errors: string[] = [];
  const warnings: string[] = [];
  if (!query) errors.push('评测题 query 不能为空');
  if (docs.length === 0 && chunkIds.length === 0) errors.push('请至少选择一个期望文档或期望切片');
  if (resolved.length === 0 && (docs.length > 0 || chunkIds.length > 0)) {
    errors.push(snippetNorm ? '期望片段未命中当前快照的可检索切片：请填写与原文一致的连续片段，或清空期望片段后使用已选期望切片' : '期望锚点无法解析到可检索切片：请选择当前快照中存在的文档，并勾选期望切片或填写期望片段');
  }
  const otherDocs: Array<{ documentId: string; title: string; matchedChunkCount: number; sections: string[] }> = [];
  if (snippetNorm) {
    for (const doc of state.documents) {
      if (doc.kbId !== (body.kbId ?? doc.kbId) || docs.includes(doc.id)) continue;
      const hits = mockLeafChunks(doc.id).filter((c) => mockNormText(c.content).includes(snippetNorm));
      if (hits.length > 0) {
        otherDocs.push({ documentId: doc.id, title: doc.title, matchedChunkCount: hits.length, sections: Array.from(new Set(hits.map((c) => c.sectionPath || '').filter(Boolean))).slice(0, 5) });
      }
    }
    if (otherDocs.length > 0) warnings.push('期望片段还出现在其他文档：' + otherDocs.map((d) => d.title).join('、') + '。如果这些文档也包含正确答案，请一并加入期望文档，避免合法引用被误判。');
  }
  const normQuery = query.toLowerCase().replace(/\s+/g, '');
  const duplicateQuestionIds = existing.filter((q) => q.id !== String(body.id ?? '') && q.query.toLowerCase().replace(/\s+/g, '') === normQuery && normQuery).map((q) => q.id);
  if (duplicateQuestionIds.length > 0) warnings.push('发现重复问题：' + duplicateQuestionIds.join(', '));
  return {
    valid: errors.length === 0,
    errors,
    warnings,
    resolvedCount: resolved.length,
    resolvedChunkIds: resolved.map((c) => c.id),
    resolvedChunks: resolved.map((c) => ({
      chunkId: c.id,
      documentId: c.documentId,
      docTitle: mockDocTitle(c.documentId),
      ordinal: c.ordinal,
      content: c.content,
      sectionPath: c.sectionPath,
      pageNo: c.pageNo,
      matchedSnippet: snippetNorm.length > 0 && mockNormText(c.content).includes(snippetNorm),
    })),
    snippetHitCount: snippetNorm ? resolved.filter((c) => mockNormText(c.content).includes(snippetNorm)).length : 0,
    otherDocs,
    duplicateQuestionIds,
  };
};
const mockSuggestion = (c: Chunk, score: number, source: string) => ({
  chunkId: c.id,
  documentId: c.documentId,
  docTitle: mockDocTitle(c.documentId),
  ordinal: c.ordinal,
  content: c.content,
  sectionPath: c.sectionPath,
  pageNo: c.pageNo,
  parentChunkId: c.parentChunkId,
  score,
  exactMatch: false,
  source,
});
export const handlers = [
  // ---------- 认证 / 元数据 ----------
  http.post('/api/auth/login', async ({ request }) => {
    const body = (await request.json().catch(() => ({}))) as { username?: string; password?: string };
    const username = String(body.username ?? '').trim();
    const password = String(body.password ?? '');
    if (!username || !password || !MOCK_USERS[username]) {
      return fail(401, 'AUTH_UNAUTHENTICATED', '用户名或密码错误');
    }
    const roles = MOCK_USERS[username];
    return ok({
      userId: username,
      roles,
      capabilities: mockCapabilities(roles),
      token: `mock-token-${username}`,
      expiresAt: new Date(Date.now() + 8 * 3600_000).toISOString(),
    });
  }),
  http.post('/api/auth/logout', () => ok({ loggedOut: true })),
  http.get('/api/auth/me', ({ request }) => {
    const user = actorOf(request);
    if (!user) return fail(401, 'AUTH_UNAUTHENTICATED', '未识别请求身份');
    const roles = rolesOf(request);
    return ok({ userId: user, roles, capabilities: mockCapabilities(roles) });
  }),
  http.get('/api/capabilities', ({ request }) => {
    const user = actorOf(request);
    if (!user) return fail(401, 'AUTH_UNAUTHENTICATED', '未识别请求身份');
    return ok({ userId: user, roles: rolesOf(request), capabilities: mockCapabilities(rolesOf(request)) });
  }),
  http.get('/api/dictionaries', () =>
    ok({
      documentTypes: ['PDF', 'MARKDOWN', 'HTML', 'TXT', 'CSV', 'XLSX', 'DOCX'],
      strategies: ['FIXED_WINDOW', 'SEMANTIC', 'STRUCTURAL_CLAUSE', 'PARENT_CHILD', 'RECURSIVE_SECTION', 'ROW_RECORD'],
      intents: ['KEYWORD', 'SEMANTIC', 'RELATIONAL'],
      buildStages: ['PARSE', 'CHUNK', 'EMBED', 'INDEX', 'GRAPH', 'EVAL'],
      buildStatuses: ['PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED'],
      snapshotStatuses: ['BUILDING', 'VALIDATED', 'REJECTED', 'FAILED', 'PUBLISHED', 'ROLLED_BACK'],
      deploymentStatuses: ['GRAYING', 'ACTIVE', 'PAUSED', 'SUPERSEDED', 'ROLLED_BACK'],
      relationTypes: ['PART_OF', 'DEPENDS_ON', 'CAUSES', 'DEFINED_AS', 'BELONGS_TO'],
      reviewTypes: ['PARSE_FAIL', 'ENTITY_MERGE', 'GRAPH_RELATION'],
      reviewStatuses: ['PENDING', 'RESOLVED'],
      evalCategories: ['KEYWORD', 'SEMANTIC', 'RELATIONAL'],
      permissions: ['READ', 'WRITE', 'ADMIN'],
      principalTypes: ['USER', 'ROLE'],
    }),
  ),

  // ---------- 知识库 ----------
  http.get('/api/kbs', ({ request }) => {
    const user = actorOf(request);
    if (!user) return fail(401, 'AUTH_UNAUTHENTICATED', '未识别请求身份');
    const url = new URL(request.url);
    const q = (url.searchParams.get('q') ?? '').trim().toLowerCase();
    const visible = state.kbs
      .filter((kb) => canReadKb(kb, user, rolesOf(request)))
      .filter((kb) => !q || kb.name.toLowerCase().includes(q) || (kb.description ?? '').toLowerCase().includes(q) || kb.id.toLowerCase().includes(q));
    return ok(paginate(visible, url));
  }),
  http.get('/api/kbs/deleted', ({ request }) => {
    const user = actorOf(request);
    if (!user) return fail(401, 'AUTH_UNAUTHENTICATED', '未识别请求身份');
    return ok(state.deletedKbs ?? []);
  }),
  http.get('/api/kbs/document-counts', () =>
    ok(Object.fromEntries(state.kbs.map((kb) => [kb.id, state.documents.filter((d) => d.kbId === kb.id).length]))),
  ),
  http.post('/api/kbs/:id/restore', ({ params }) => {
    const list = state.deletedKbs ?? [];
    const idx = list.findIndex((k) => k.id === params.id);
    if (idx < 0) return fail(404, 'RESOURCE_NOT_FOUND', '回收站中不存在该知识空间');
    const kb = list[idx];
    list.splice(idx, 1);
    const now = new Date().toISOString();
    const restored: Kb = {
      id: kb.id,
      name: kb.name,
      ownerId: kb.ownerId,
      acl: kb.acl,
      defaultStrategy: kb.defaultStrategy,
      chunkConfig: kb.chunkConfig,
      description: kb.description ?? null,
      createdAt: kb.createdAt,
      updatedAt: now,
    };
    state.kbs.unshift(restored);
    return ok({ restored: true, id: kb.id, restoredDocuments: 0 });
  }),
  http.post('/api/kbs', async ({ request }) => {
    const user = actorOf(request);
    if (!user) return fail(401, 'AUTH_UNAUTHENTICATED', '未识别请求身份');
    const body = (await request.json()) as { name?: string; description?: string; defaultStrategy?: string; chunkConfig?: Record<string, unknown> };
    const name = (body.name ?? '').trim();
    if (!name) return fail(400, 'VALIDATION_FAILED', 'name 不能为空');
    if (state.kbs.some((kb) => kb.ownerId === user && kb.name === name)) return fail(409, 'RESOURCE_CONFLICT', '同一 owner 下知识空间名称已存在');
    const now = new Date().toISOString();
    const kb: Kb = {
      id: nextId('kb'),
      name,
      ownerId: user,
      acl: [{ principalType: 'USER', principalId: user, permission: 'ADMIN' }],
      defaultStrategy: body.defaultStrategy ?? null,
      chunkConfig: body.chunkConfig ?? null,
      description: body.description ?? null,
      createdAt: now,
      updatedAt: now,
    };
    state.kbs.unshift(kb);
    audit(request, null, 'CREATE', { type: 'KB', name });
    return ok(kb);
  }),
  http.get('/api/kbs/:id', ({ params }) => {
    const kb = state.kbs.find((k) => k.id === params.id);
    if (!kb) return fail(404, 'RESOURCE_NOT_FOUND', '知识空间不存在');
    return ok(kb);
  }),
  http.put('/api/kbs/:id', async ({ request, params }) => {
    const kb = state.kbs.find((k) => k.id === params.id);
    if (!kb) return fail(404, 'RESOURCE_NOT_FOUND', '知识空间不存在');
    const body = (await request.json()) as { name?: string; description?: string; defaultStrategy?: string; chunkConfig?: Record<string, unknown> };
    if (body.name) kb.name = body.name.trim();
    if (body.description !== undefined) kb.description = body.description || null;
    if (body.defaultStrategy !== undefined) kb.defaultStrategy = body.defaultStrategy;
    if (body.chunkConfig !== undefined) kb.chunkConfig = body.chunkConfig;
    kb.updatedAt = new Date().toISOString();
    audit(request, null, 'UPDATE', { type: 'KB', name: kb.name });
    return ok(kb);
  }),
  http.delete('/api/kbs/:id', ({ request, params }) => {
    const idx = state.kbs.findIndex((k) => k.id === params.id);
    if (idx < 0) return fail(404, 'RESOURCE_NOT_FOUND', '知识空间不存在');
    const kb = state.kbs[idx];
    const reason = new URL(request.url).searchParams.get('reason') ?? undefined;
    const docs = state.documents.filter((d) => d.kbId === kb.id);
    state.documents = state.documents.filter((d) => d.kbId !== kb.id);
    state.kbs.splice(idx, 1);
    state.deletedKbs = [{ ...kb, deleted: true }, ...(state.deletedKbs ?? [])];
    audit(request, null, 'DELETE', { type: 'KB', cascade: true, deletedDocuments: docs.length, reason });
    return ok({ deleted: true, deletedDocuments: docs.length, reason });
  }),
  http.put('/api/kbs/:id/acl', async ({ request, params }) => {
    const kb = state.kbs.find((k) => k.id === params.id);
    if (!kb) return fail(404, 'RESOURCE_NOT_FOUND', '知识空间不存在');
    const body = (await request.json()) as { acl?: Kb['acl'] };
    const entries = body.acl ?? [];
    if (!entries.some((e) => e.principalType === 'USER' && e.principalId === kb.ownerId)) {
      entries.unshift({ principalType: 'USER', principalId: kb.ownerId, permission: 'ADMIN' });
    }
    kb.acl = entries;
    kb.updatedAt = new Date().toISOString();
    audit(request, null, 'ACL_UPDATE', { type: 'KB', acl: entries });
    return ok(kb);
  }),
  http.get('/api/kbs/:id/members', ({ params }) => {
    const kb = state.kbs.find((k) => k.id === params.id);
    if (!kb) return fail(404, 'RESOURCE_NOT_FOUND', '知识空间不存在');
    return ok(kbMembers(kb));
  }),
  http.post('/api/kbs/:id/members', async ({ request, params }) => {
    const kb = state.kbs.find((k) => k.id === params.id);
    if (!kb) return fail(404, 'RESOURCE_NOT_FOUND', '知识空间不存在');
    const body = (await request.json()) as { principalType?: string; principalId?: string; permission?: string };
    const type = String(body.principalType ?? '').toUpperCase();
    const id = String(body.principalId ?? '').trim();
    const perm = String(body.permission ?? '').toUpperCase();
    if ((type !== 'USER' && type !== 'ROLE') || !id || !['READ', 'WRITE', 'ADMIN'].includes(perm)) {
      return fail(400, 'VALIDATION_FAILED', 'principalType / principalId / permission 不合法');
    }
    kb.acl = kb.acl.filter((e) => !(e.principalType === type && e.principalId === id));
    kb.acl.push({ principalType: type as Kb['acl'][number]['principalType'], principalId: id, permission: perm as Kb['acl'][number]['permission'] });
    kb.updatedAt = new Date().toISOString();
    audit(request, null, 'ACL_UPDATE', { type: 'KB', principalType: type, principalId: id, permission: perm });
    return ok(kbMembers(kb));
  }),
  http.delete('/api/kbs/:id/members/:principalType/:principalId', ({ request, params }) => {
    const kb = state.kbs.find((k) => k.id === params.id);
    if (!kb) return fail(404, 'RESOURCE_NOT_FOUND', '知识空间不存在');
    const type = String(params.principalType).toUpperCase();
    const id = String(params.principalId);
    const before = kb.acl.length;
    kb.acl = kb.acl.filter((e) => !(e.principalType === type && e.principalId === id));
    if (kb.acl.length === before) return fail(404, 'RESOURCE_NOT_FOUND', '成员不存在');
    kb.updatedAt = new Date().toISOString();
    audit(request, null, 'ACL_UPDATE', { type: 'KB', removed: id });
    return ok(kbMembers(kb));
  }),
  http.get('/api/kbs/:id/snapshots', ({ request, params }) => {
    const url = new URL(request.url);
    const kbId = String(params.id);
    const deployments = state.deployments.filter((d) => d.kbId === kbId);
    const activeSnap = deployments.find((d) => d.status === 'ACTIVE')?.snapshotId;
    const graySnap = deployments.find((d) => d.status === 'GRAYING' || d.status === 'PAUSED')?.snapshotId;
    const list = Object.values(state.snapshots)
      .filter((s) => s.kbId === kbId)
      .sort((a, b) => new Date(b.createdAt).getTime() - new Date(a.createdAt).getTime())
      .map((s) => {
        const build = state.builds.get(s.taskId);
        const evalData = ((build?.task.checkpoint?.stageData as Record<string, unknown> | undefined)?.eval ?? null) as Record<string, unknown> | null;
        const metrics = s.metrics ?? {};
        return {
          id: s.id,
          kbId: s.kbId,
          buildTaskId: s.taskId,
          status: s.status,
          chunkCount: s.chunkCount ?? null,
          docCount: s.docCount ?? null,
          createdAt: s.createdAt,
          updatedAt: s.updatedAt ?? s.createdAt,
          metrics,
          active: s.id === activeSnap,
          graying: s.id === graySnap,
          purged: Boolean(s.purged || metrics.purged),
          evalGate: (metrics.eval as Record<string, unknown> | undefined)?.gate ?? (evalData?.metrics as Record<string, unknown> | undefined)?.gate ?? null,
        };
      });
    return ok(paginate(list, url));
  }),
  http.get('/api/snapshots/:id/eval', ({ params }) => {
    const snap = state.snapshots[String(params.id)];
    if (!snap) return fail(404, 'RESOURCE_NOT_FOUND', '快照不存在');
    const build = state.builds.get(snap.taskId);
    const evalData = ((build?.task.checkpoint?.stageData as Record<string, unknown> | undefined)?.eval ?? null) as Record<string, unknown> | null;
    const latestEntry = Array.from(state.evalRuns.values()).find((r) => r.run.snapshotId === snap.id);
    return ok({
      snapshotId: snap.id,
      kbId: snap.kbId,
      status: snap.status,
      eval: (snap.metrics?.eval as Record<string, unknown> | undefined) ?? evalData?.metrics ?? null,
      latestRun: latestEntry
        ? { id: latestEntry.run.id, snapshot_id: snap.id, status: latestEntry.run.status, metrics: latestEntry.run.metrics, created_at: latestEntry.run.createdAt }
        : null,
    });
  }),
  http.post('/api/snapshots/:id/purge', ({ request, params }) => {
    const snap = state.snapshots[String(params.id)];
    if (!snap) return fail(404, 'RESOURCE_NOT_FOUND', '快照不存在');
    if (snap.status === 'BUILDING') return fail(409, 'BUILD_STATE_INVALID', '构建中的快照不可清理');
    if (state.deployments.some((d) => d.snapshotId === snap.id && ['ACTIVE', 'GRAYING', 'PAUSED'].includes(d.status))) {
      return fail(409, 'BUILD_STATE_INVALID', '当前生效或灰度中的快照不可清理');
    }
    if (snap.purged) return ok({ snapshotId: snap.id, purged: true, alreadyPurged: true });
    snap.purged = true;
    snap.metrics = { ...(snap.metrics ?? {}), purged: true };
    audit(request, null, 'SNAPSHOT_PURGE', { snapshotId: snap.id });
    return ok({ snapshotId: snap.id, kbId: snap.kbId, purged: true, eventId: nextId('evt') });
  }),
  http.get('/api/kbs/:id/documents', ({ request, params }) => {
    const url = new URL(request.url);
    const q = (url.searchParams.get('q') ?? '').trim().toLowerCase();
    const docs = state.documents
      .filter((d) => d.kbId === params.id)
      .filter((d) => !q || d.title.toLowerCase().includes(q) || (d.sourceName ?? '').toLowerCase().includes(q) || d.id.toLowerCase().includes(q));
    return ok(paginate(docs, url));
  }),
  http.get('/api/kbs/:id/documents/summaries', ({ request, params }) => {
    const url = new URL(request.url);
    const q = (url.searchParams.get('q') ?? '').trim().toLowerCase();
    const tag = url.searchParams.get('tag') ?? '';
    const status = url.searchParams.get('status') ?? '';
    const sort = url.searchParams.get('sort') ?? 'updatedAt';
    const order = url.searchParams.get('order') ?? 'desc';
    const rows = state.documents
      .filter((d) => d.kbId === params.id)
      .filter((d) => !q || d.title.toLowerCase().includes(q) || (d.sourceName ?? '').toLowerCase().includes(q) || d.id.toLowerCase().includes(q))
      .filter((d) => !tag || (d.tags ?? []).includes(tag))
      .map((d) => {
        const revs = state.revisions[d.id] ?? [];
        const rev = revs[revs.length - 1];
        const statusKey = !rev ? 'NONE' : rev.parseStatus === 'FAILED' || rev.status === 'FAILED' ? 'PARSE_FAILED' : d.indexedAt ? 'READY' : 'PARSED';
        return {
          ...d,
          parseStatus: statusKey,
          parseError: rev?.parseError ?? null,
          pageCount: rev?.pageCount ?? null,
          chunkCount: (state.chunks[d.id] ?? []).length,
          revisionVersion: rev?.version ?? null,
        };
      })
      .filter((d) => !status || status === 'ALL' || d.parseStatus === status)
      .sort((a, b) => {
        const av = sort === 'title' ? a.title : String((a as unknown as Record<string, unknown>)[sort] ?? '');
        const bv = sort === 'title' ? b.title : String((b as unknown as Record<string, unknown>)[sort] ?? '');
        return order === 'asc' ? av.localeCompare(bv) : bv.localeCompare(av);
      });
    return ok(paginate(rows, url));
  }),
  http.get('/api/kbs/:id/deployments', ({ request, params }) => {
    const url = new URL(request.url);
    const list = state.deployments.filter((d) => d.kbId === params.id).sort((a, b) => b.version - a.version);
    return ok(paginate(list, url));
  }),

  // ---------- 文档 ----------
  http.post('/api/documents', async ({ request }) => {
    const user = actorOf(request);
    if (!user) return fail(401, 'AUTH_UNAUTHENTICATED', '未识别请求身份');
    const form = await request.formData();
    const kbId = String(form.get('kbId') ?? '');
    const file = form.get('file');
    const kb = state.kbs.find((k) => k.id === kbId);
    if (!kb) return fail(404, 'RESOURCE_NOT_FOUND', '知识空间不存在');
    if (!file || typeof file === 'string') return fail(400, 'VALIDATION_FAILED', '缺少文件');
    const blob = file as Blob & { name?: string };
    const bytes = new Uint8Array(await blob.arrayBuffer());
    if (bytes.length === 0) return fail(400, 'INGEST_EMPTY_FILE', '文件为空');
    const isZip = bytes[0] === 0x50 && bytes[1] === 0x4b;
    const name = String(form.get('fileName') ?? '') || blob.name || 'upload.bin';
    if (name.toLowerCase().endsWith('.pdf') && isZip) {
      audit(request, null, 'CREATE', { fileName: name }, 'FAILED', 'INGEST_TYPE_MISMATCH');
      return fail(415, 'INGEST_TYPE_MISMATCH', '文件真实内容为 ZIP，与声明格式 PDF 不符');
    }
    if (!/\.(md|markdown|pdf|html|htm|txt|csv|xlsx|xls)$/i.test(name)) return fail(415, 'INGEST_UNSUPPORTED_TYPE', '不支持的文件类型');
    const text = new TextDecoder('utf-8').decode(bytes).replace(/\0/g, '');
    const now = new Date().toISOString();
    const docId = nextId('doc');
    const revId = nextId('rev');
    const title = String(form.get('title') ?? '') || name.replace(/\.[^.]+$/, '');
    const tagsRaw = String(form.get('tags') ?? '');
    const tags = tagsRaw ? tagsRaw.split(',').map((t) => t.trim()).filter(Boolean) : [];
    const doc: DocumentRecord = {
      id: docId,
      kbId,
      title,
      sourceUri: `mock://${docId}`,
      sourceName: name,
      fileType: name.split('.').pop()?.toUpperCase() ?? 'TEXT',
      tags,
      acl: kb.acl,
      activeRevisionId: null,
      deletedAt: null,
      createdBy: user,
      createdAt: now,
      updatedAt: now,
      indexedAt: null,
      indexRevisionId: null,
      indexSnapshotId: null,
      metadata: {},
    };
    const revision: DocumentRevision = {
      id: revId,
      documentId: docId,
      version: 1,
      status: 'PARSED',
      createdBy: user,
      createdAt: now,
      updatedAt: now,
      parseStatus: 'PARSED',
      parseError: null,
      pageCount: Math.max(1, Math.ceil(text.length / 1500)),
      parsed: { title, type: doc.fileType, blocks: [{ sectionPath: '正文', pageNo: 1, content: text }], tables: [], pageCount: 1, meta: {} },
      parseMeta: { pageCount: 1, totalChars: text.length, avgCharsPerPage: text.length, blankPages: 0, blankPageRatio: 0, replacementCharRatio: 0, degradeActions: [], missingPages: [] },
    };
    state.documents.unshift(doc);
    state.revisions[docId] = [revision];
    state.chunks[docId] = buildChunks(docId, revId, kbId, text);
    audit(request, docId, 'CREATE', { fileName: name, chunks: state.chunks[docId].length });
    const result: UploadResult = {
      documentId: docId,
      revisionId: revId,
      version: 1,
      parseStatus: 'PARSED',
      failureReason: null,
      errorCode: null,
      pageCount: revision.pageCount,
      ocrMeta: null,
      degradeActions: [],
      missingPages: [],
      reviewTaskId: null,
      title,
    };
    return ok(result);
  }),
  http.get('/api/documents/:id', ({ params }) => {
    const doc = state.documents.find((d) => d.id === params.id);
    if (!doc) return fail(404, 'RESOURCE_NOT_FOUND', '文档不存在');
    const revs = state.revisions[doc.id] ?? [];
    const active = revs.find((r) => r.id === doc.activeRevisionId) ?? null;
    const latest = revs[revs.length - 1] ?? null;
    return ok({ document: doc, activeRevision: active, latestRevision: latest });
  }),
  http.put('/api/documents/:id', async ({ request, params }) => {
    const doc = state.documents.find((d) => d.id === params.id);
    if (!doc) return fail(404, 'RESOURCE_NOT_FOUND', '文档不存在');
    const body = (await request.json()) as { title?: string; tags?: string[]; acl?: DocumentRecord['acl'] };
    if (body.title !== undefined) doc.title = body.title;
    if (body.tags !== undefined) doc.tags = body.tags;
    if (body.acl !== undefined) doc.acl = body.acl;
    doc.updatedAt = new Date().toISOString();
    audit(request, doc.id, body.acl ? 'ACL_UPDATE' : 'UPDATE', { title: doc.title });
    return ok(doc);
  }),
  http.delete('/api/documents/:id', ({ request, params }) => {
    const idx = state.documents.findIndex((d) => d.id === params.id);
    if (idx < 0) return fail(404, 'RESOURCE_NOT_FOUND', '文档不存在');
    const [doc] = state.documents.splice(idx, 1);
    audit(request, doc.id, 'DELETE', { title: doc.title });
    return ok({ deleted: true });
  }),
  http.post('/api/documents/:id/revisions', async ({ request, params }) => {
    const doc = state.documents.find((d) => d.id === params.id);
    if (!doc) return fail(404, 'RESOURCE_NOT_FOUND', '文档不存在');
    const form = await request.formData();
    const file = form.get('file');
    if (!file || typeof file === 'string') return fail(400, 'VALIDATION_FAILED', '缺少文件');
    const text = new TextDecoder('utf-8').decode(new Uint8Array(await (file as Blob).arrayBuffer())).replace(/\0/g, '');
    const revs = state.revisions[doc.id] ?? [];
    const version = revs.length + 1;
    const revId = nextId('rev');
    const now = new Date().toISOString();
    const revision: DocumentRevision = {
      id: revId,
      documentId: doc.id,
      version,
      status: 'PARSED',
      createdBy: actorOf(request) ?? 'alice',
      createdAt: now,
      updatedAt: now,
      parseStatus: 'PARSED',
      parseError: null,
      pageCount: 1,
      parsed: { title: doc.title, type: doc.fileType, blocks: [{ sectionPath: '正文', pageNo: 1, content: text }], tables: [], pageCount: 1, meta: {} },
      parseMeta: { pageCount: 1, totalChars: text.length, avgCharsPerPage: text.length, blankPages: 0, blankPageRatio: 0, replacementCharRatio: 0, degradeActions: [], missingPages: [] },
    };
    revs.push(revision);
    state.revisions[doc.id] = revs;
    state.chunks[doc.id] = buildChunks(doc.id, revId, doc.kbId, text);
    audit(request, doc.id, 'UPDATE', { version });
    return ok({ documentId: doc.id, revisionId: revId, version, parseStatus: 'PARSED', failureReason: null, errorCode: null, pageCount: 1, ocrMeta: null, degradeActions: [], missingPages: [], reviewTaskId: null, title: doc.title });
  }),
  http.get('/api/documents/:id/revisions', ({ request, params }) => {
    const revs = [...(state.revisions[String(params.id)] ?? [])].reverse();
    return ok(paginate(revs, new URL(request.url)));
  }),
  http.get('/api/documents/:id/chunks', ({ params }) => {
    const doc = state.documents.find((d) => d.id === params.id);
    if (!doc) return fail(404, 'RESOURCE_NOT_FOUND', '文档不存在');
    return ok(state.chunks[doc.id] ?? []);
  }),
  http.post('/api/documents/:id/rebuild', async ({ request, params }) => {
    const doc = state.documents.find((d) => d.id === params.id);
    if (!doc) return fail(404, 'RESOURCE_NOT_FOUND', '文档不存在');
    const build = startBuildTask(doc.kbId);
    audit(request, doc.id, 'BUILD', { rebuild: true });
    return HttpResponse.json({ code: 'OK', message: 'success', data: { buildTaskId: build.task.id }, traceId: newTraceId() }, { status: 202 });
  }),
  http.get('/api/documents/:id/revisions/:revisionId/chunks', ({ params }) => {
    const revs = state.revisions[String(params.id)] ?? [];
    if (!revs.some((r) => r.id === params.revisionId)) return fail(404, 'RESOURCE_NOT_FOUND', '文档版本不存在');
    return ok((state.chunks[String(params.id)] ?? []).filter((c) => c.revisionId === params.revisionId));
  }),
  http.get('/api/documents/:id/raw', ({ request, params }) => {
    const doc = state.documents.find((d) => d.id === params.id);
    if (!doc) return fail(404, 'RESOURCE_NOT_FOUND', '文档不存在');
    const revs = state.revisions[doc.id] ?? [];
    const revisionId = new URL(request.url).searchParams.get('revisionId');
    const rev = revisionId ? revs.find((r) => r.id === revisionId) : revs[revs.length - 1];
    if (!rev) return fail(404, 'RESOURCE_NOT_FOUND', '文档版本不存在');
    const text = (rev.parsed?.blocks ?? []).map((b) => b.content).join('\n\n');
    return ok({ documentId: doc.id, revisionId: rev.id, version: rev.version, source: 'parsed', text, pageCount: rev.pageCount });
  }),
  http.post('/api/documents/:id/revisions/:revisionId/reparse', ({ request, params }) => {
    const revs = state.revisions[String(params.id)] ?? [];
    const rev = revs.find((r) => r.id === params.revisionId);
    if (!rev) return fail(404, 'RESOURCE_NOT_FOUND', '文档版本不存在');
    rev.parseStatus = 'PARSED';
    rev.status = 'PARSED';
    rev.parseError = null;
    rev.updatedAt = new Date().toISOString();
    audit(request, String(params.id), 'REPARSE', { revisionId: rev.id });
    return ok({
      revisionId: rev.id,
      parseStatus: 'PARSED',
      failureReason: null,
      errorCode: null,
      pageCount: rev.pageCount ?? 1,
      ocrMeta: null,
      degradeActions: [],
      missingPages: [],
      reviewTaskId: null,
    });
  }),
  http.post('/api/documents/:id/source-sync', ({ request, params }) => {
    const doc = state.documents.find((d) => d.id === params.id);
    if (!doc) return fail(404, 'RESOURCE_NOT_FOUND', '文档不存在');
    const source = doc.metadata && typeof doc.metadata.sourceUrl === 'string' ? doc.metadata.sourceUrl : null;
    if (!source) return ok({ documentId: doc.id, checked: false, reason: 'no_external_source' });
    const now = new Date().toISOString();
    doc.metadata = { ...(doc.metadata ?? {}), sourceUpdatedAt: now };
    audit(request, doc.id, 'SOURCE_CHANGE', { source, sourceUpdatedAt: now });
    return ok({ documentId: doc.id, checked: true, source, changed: true, remoteUpdatedAt: now, previousUpdatedAt: doc.updatedAt, recorded: true });
  }),
  http.get('/api/chunks/:id/stats', ({ params }) => {
    const found = findChunk(String(params.id));
    if (!found) return fail(404, 'RESOURCE_NOT_FOUND', '切片不存在');
    const cited = Object.values(state.traces).filter((t) => t.citedChunkIds.includes(found.chunk.id));
    return ok({
      chunkId: found.chunk.id,
      documentId: found.doc.id,
      kbId: found.chunk.kbId,
      citedCount: cited.length,
      lastCitedAt: cited.length > 0 ? cited[cited.length - 1].createdAt : null,
    });
  }),
  http.get('/api/chunks/:id', ({ params }) => {
    const found = findChunk(String(params.id));
    if (!found) return fail(404, 'RESOURCE_NOT_FOUND', '切片不存在');
    return ok({
      chunk: found.chunk,
      document: { id: found.doc.id, title: found.doc.title, sourceName: found.doc.sourceName ?? '', kbId: found.doc.kbId },
    });
  }),

  // ---------- 构建 ----------
  http.post('/api/builds', async ({ request }) => {
    const body = (await request.json()) as { kbId?: string; mode?: string };
    if (!body.kbId || !state.kbs.some((k) => k.id === body.kbId)) return fail(404, 'RESOURCE_NOT_FOUND', '知识空间不存在');
    const running = Array.from(state.builds.values()).find((b) => b.task.kbId === body.kbId && (b.task.status === 'RUNNING' || b.task.status === 'PENDING'));
    if (running) return fail(409, 'BUILD_LOCKED', '该知识空间已有构建进行中');
    const build = startBuildTask(body.kbId, body.mode ?? 'INCREMENTAL');
    audit(request, null, 'BUILD', { kbId: body.kbId, mode: body.mode ?? 'INCREMENTAL' });
    return HttpResponse.json(
      { code: 'OK', message: 'success', data: { buildTaskId: build.task.id, snapshotId: build.snapshotId, status: build.task.status }, traceId: newTraceId() },
      { status: 202 },
    );
  }),
  http.get('/api/builds', ({ request }) => {
    const url = new URL(request.url);
    const kbId = url.searchParams.get('kbId');
    const status = url.searchParams.get('status');
    const all = Array.from(state.builds.values());
    all.forEach((b) => refreshBuild(b));
    const filtered = all
      .filter((b) => (!kbId || b.task.kbId === kbId) && (!status || b.task.status === status))
      .map((b) => b.task)
      .sort((a, b) => new Date(b.createdAt).getTime() - new Date(a.createdAt).getTime());
    return ok(paginate(filtered, url));
  }),
  http.get('/api/builds/:id', ({ params }) => {
    const build = state.builds.get(String(params.id));
    if (!build) return fail(404, 'RESOURCE_NOT_FOUND', '构建任务不存在');
    refreshBuild(build);
    return ok(build.task);
  }),
  http.post('/api/builds/:id/cancel', ({ request, params }) => {
    const build = state.builds.get(String(params.id));
    if (!build) return fail(404, 'RESOURCE_NOT_FOUND', '构建任务不存在');
    if (build.task.status !== 'RUNNING' && build.task.status !== 'PENDING') {
      return fail(409, 'BUILD_STATE_INVALID', '仅进行中的构建可取消');
    }
    build.task.status = 'CANCELLED';
    build.task.updatedAt = new Date().toISOString();
    const snap = state.snapshots[build.snapshotId];
    if (snap && snap.status === 'BUILDING') snap.status = 'FAILED';
    audit(request, null, 'BUILD_CANCEL', { buildTaskId: build.task.id });
    return ok(build.task);
  }),
  http.post('/api/builds/:id/stages/:stage/rerun', async ({ request, params }) => {
    const build = state.builds.get(String(params.id));
    if (!build) return fail(404, 'RESOURCE_NOT_FOUND', '构建任务不存在');
    const next = startBuildTask(build.task.kbId, build.task.mode);
    audit(request, null, 'BUILD', { rerunStage: params.stage });
    return HttpResponse.json({ code: 'OK', message: 'success', data: { buildTaskId: next.task.id }, traceId: newTraceId() }, { status: 202 });
  }),
  http.post('/api/builds/:id/resume', async ({ request, params }) => {
    const build = state.builds.get(String(params.id));
    if (!build) return fail(404, 'RESOURCE_NOT_FOUND', '构建任务不存在');
    build.startedAt = Date.now();
    build.task.status = 'RUNNING';
    build.task.stage = 'PARSE';
    audit(request, null, 'BUILD', { resume: true });
    return HttpResponse.json({ code: 'OK', message: 'success', data: { buildTaskId: build.task.id, status: 'RUNNING' }, traceId: newTraceId() }, { status: 202 });
  }),

  // ---------- 发布 ----------
  http.post('/api/deployments', async ({ request }) => {
    const body = (await request.json()) as { kbId?: string; snapshotId?: string; grayRatio?: number; dualRun?: boolean };
    const kb = state.kbs.find((k) => k.id === body.kbId);
    if (!kb) return fail(404, 'RESOURCE_NOT_FOUND', '知识空间不存在');
    const snapshot = body.snapshotId ? state.snapshots[body.snapshotId] : undefined;
    if (!snapshot || snapshot.kbId !== kb.id) return fail(404, 'RESOURCE_NOT_FOUND', '快照不存在');
    if (snapshot.status === 'REJECTED') return fail(422, 'EVAL_GATE_FAILED', '评测指标未达阈值，快照不可发布');
    const gray = typeof body.grayRatio === 'number' && body.grayRatio > 0 && body.grayRatio < 100;
    const version = Math.max(0, ...state.deployments.filter((d) => d.kbId === kb.id).map((d) => d.version)) + 1;
    if (!gray) {
      state.deployments.filter((d) => d.kbId === kb.id && d.status === 'ACTIVE').forEach((d) => (d.status = 'SUPERSEDED'));
      snapshot.status = 'PUBLISHED';
    }
    const now = new Date().toISOString();
    const dep: Deployment = {
      id: nextId('dep'),
      kbId: kb.id,
      snapshotId: snapshot.id,
      version,
      status: gray ? 'GRAYING' : 'ACTIVE',
      grayRatio: gray ? (body.grayRatio as number) : 0,
      dualRun: Boolean(body.dualRun),
      operator: actorOf(request) ?? 'alice',
      grayMetrics: gray
        ? { windowSeconds: 900, queryCount: 12, retrievalHitRate: makeRate(11, 12), avgLatencyMs: 420, citationAccuracy: makeRate(5, 6), negativeFeedbackRate: makeRate(1, 20), evaluatedAt: now, triggered: false }
        : null,
      pausedAt: null,
      activatedAt: gray ? null : now,
      rolledBackAt: null,
      createdAt: now,
    };
    state.deployments.unshift(dep);
    audit(request, null, 'PUBLISH', { kbId: kb.id, snapshotId: snapshot.id, grayRatio: dep.grayRatio });
    return ok(dep);
  }),
  http.post('/api/deployments/:id/rollback', async ({ request, params }) => {
    const dep = state.deployments.find((d) => d.id === params.id);
    if (!dep) return fail(404, 'RESOURCE_NOT_FOUND', '发布记录不存在');
    if (dep.status === 'SUPERSEDED' || dep.status === 'ROLLED_BACK') return fail(409, 'BUILD_STATE_INVALID', '当前发布记录不可回滚');
    dep.status = 'ROLLED_BACK';
    dep.rolledBackAt = new Date().toISOString();
    const body = (await request.json().catch(() => ({}))) as { targetSnapshotId?: string };
    const active = state.deployments.find((d) => d.kbId === dep.kbId && d.status === 'ACTIVE');
    const targetSnapshot = body.targetSnapshotId || (active && active.snapshotId !== dep.snapshotId ? active.snapshotId : dep.snapshotId);
    if (active && active.id !== dep.id) active.status = 'SUPERSEDED';
    const version = Math.max(0, ...state.deployments.filter((d) => d.kbId === dep.kbId).map((d) => d.version)) + 1;
    const now = new Date().toISOString();
    const created: Deployment = {
      id: nextId('dep'),
      kbId: dep.kbId,
      snapshotId: targetSnapshot,
      version,
      status: 'ACTIVE',
      grayRatio: 0,
      dualRun: false,
      operator: actorOf(request) ?? 'alice',
      grayMetrics: null,
      pausedAt: null,
      activatedAt: now,
      rolledBackAt: null,
      createdAt: now,
    };
    state.deployments.unshift(created);
    audit(request, null, 'ROLLBACK', { deploymentId: dep.id, targetSnapshotId: targetSnapshot });
    return ok(created);
  }),
  http.put('/api/deployments/:id/gray', async ({ request, params }) => {
    const dep = state.deployments.find((d) => d.id === params.id);
    if (!dep) return fail(404, 'RESOURCE_NOT_FOUND', '发布记录不存在');
    if (dep.status !== 'GRAYING') return fail(409, 'BUILD_STATE_INVALID', '仅 GRAYING 状态可调整灰度');
    const body = (await request.json()) as { grayRatio?: number; dualRun?: boolean };
    if (typeof body.grayRatio === 'number') dep.grayRatio = Math.max(0, Math.min(100, body.grayRatio));
    if (typeof body.dualRun === 'boolean') dep.dualRun = body.dualRun;
    return ok(dep);
  }),
  http.post('/api/deployments/:id/pause', ({ params }) => {
    const dep = state.deployments.find((d) => d.id === params.id);
    if (!dep) return fail(404, 'RESOURCE_NOT_FOUND', '发布记录不存在');
    if (dep.status !== 'GRAYING') return fail(409, 'BUILD_STATE_INVALID', '当前状态不可暂停');
    dep.status = 'PAUSED';
    dep.pausedAt = new Date().toISOString();
    return ok(dep);
  }),
  http.post('/api/deployments/:id/resume', ({ params }) => {
    const dep = state.deployments.find((d) => d.id === params.id);
    if (!dep) return fail(404, 'RESOURCE_NOT_FOUND', '发布记录不存在');
    if (dep.status !== 'PAUSED') return fail(409, 'BUILD_STATE_INVALID', '当前状态不可恢复灰度');
    dep.status = 'GRAYING';
    return ok(dep);
  }),
  http.post('/api/deployments/:id/promote', ({ params }) => {
    const dep = state.deployments.find((d) => d.id === params.id);
    if (!dep) return fail(404, 'RESOURCE_NOT_FOUND', '发布记录不存在');
    if (dep.status !== 'GRAYING' && dep.status !== 'PAUSED') return fail(409, 'BUILD_STATE_INVALID', '当前状态不可转正');
    state.deployments.filter((d) => d.kbId === dep.kbId && d.status === 'ACTIVE').forEach((d) => (d.status = 'SUPERSEDED'));
    dep.status = 'ACTIVE';
    dep.activatedAt = new Date().toISOString();
    return ok(dep);
  }),
  http.get('/api/deployments/gray-thresholds', () =>
    ok({ windowSeconds: 900, minHitRate: 0.8, maxAvgLatencyMs: 8000, minCitationAccuracy: 0.85, maxNegativeFeedbackRate: 0.1 }),
  ),
  http.get('/api/deployments/dual-run-coverage', ({ request }) => {
    const kbId = new URL(request.url).searchParams.get('kbId');
    return ok({ kbId, dualRunDeployments: state.deployments.filter((d) => d.kbId === kbId && d.dualRun).length, queries: 0 });
  }),

  // ---------- 搜索 / 查询 / trace ----------
  http.post('/api/search', async ({ request }) => {
    const body = (await request.json()) as { kbId?: string; query?: string; topK?: number };
    if (!body.kbId) return fail(400, 'VALIDATION_FAILED', 'kbId 不能为空');
    if (!body.query || !body.query.trim()) return fail(400, 'VALIDATION_FAILED', 'query 不能为空');
    const outcome = makeSearchOutcome(body.kbId, body.query.trim(), body.topK ?? 5);
    storeTrace(outcome, null, outcome.assembled.map((a) => a.chunkId), null);
    return ok(outcome);
  }),
  http.post('/api/query', async ({ request }) => {
    const body = (await request.json()) as { kbId?: string; query?: string; sessionId?: string; topK?: number };
    if (!body.kbId || !body.query) return fail(400, 'VALIDATION_FAILED', 'kbId 与 query 不能为空');
    const outcome = makeSearchOutcome(body.kbId, body.query.trim(), body.topK ?? 5);
    const top = outcome.assembled[0];
    const insufficient = !top;
    const answer = insufficient ? '证据不足，无法根据当前知识库回答该问题。' : `${top.content} [1]`;
    const citations: Citation[] = insufficient ? [] : [toCitation(findChunk(top.chunkId)!.chunk, findChunk(top.chunkId)!.doc, 1)];
    const conversation = ensureConversation(body.sessionId, body.kbId, request);
    conversation.messages.push({ id: nextId('msg'), role: 'user', content: body.query, citations: [], tokenCount: 10, createdAt: new Date().toISOString() });
    conversation.messages.push({ id: nextId('msg'), role: 'assistant', content: answer, citations, tokenCount: 40, createdAt: new Date().toISOString() });
    storeTrace(outcome, { answer, citations, insufficientEvidence: insufficient }, citations.map((c) => c.chunkId), { system: '你是企业知识库问答助手', user: `问题：${body.query}` });
    return ok({
      answer,
      citations,
      insufficientEvidence: insufficient,
      traceId: outcome.traceId,
      sessionId: conversation.id,
      intent: outcome.intent,
      exactMatch: false,
      degraded: false,
      failedPaths: [],
      latencyMs: 28,
      firstTokenMs: 12,
      promptTokens: 420,
      completionTokens: 64,
      cost: 0.004,
      model: 'local-extractive@1',
      stages: outcome.stages,
      cached: false,
      topScore: top ? top.score : 0,
    });
  }),
  http.post('/api/query/stream', async ({ request }) => {
    const body = (await request.json()) as { kbId?: string; query?: string; sessionId?: string; topK?: number };
    if (!body.kbId || !body.query) return fail(400, 'VALIDATION_FAILED', 'kbId 与 query 不能为空');
    const outcome = makeSearchOutcome(body.kbId, body.query.trim(), body.topK ?? 5);
    const top = outcome.assembled[0];
    const insufficient = !top;
    const answer = insufficient ? '证据不足，无法根据当前知识库回答该问题。' : `${top.content} [1]`;
    const conversation = ensureConversation(body.sessionId, body.kbId, request);
    conversation.messages.push({ id: nextId('msg'), role: 'user', content: body.query, citations: [], tokenCount: 10, createdAt: new Date().toISOString() });
    const assistantId = nextId('msg');
    const citation: Citation | null = insufficient ? null : toCitation(findChunk(top.chunkId)!.chunk, findChunk(top.chunkId)!.doc, 1);
    const citations = citation ? [citation] : [];
    conversation.messages.push({ id: assistantId, role: 'assistant', content: answer, citations, tokenCount: 40, createdAt: new Date().toISOString() });
    storeTrace(outcome, { answer, citations, insufficientEvidence: insufficient }, citations.map((c) => c.chunkId), { system: '你是企业知识库问答助手', user: `问题：${body.query}` });

    const encoder = new TextEncoder();
    const frames: string[] = [];
    const send = (event: string, data: unknown) => frames.push(`event:${event}\ndata:${JSON.stringify(data)}\n\n`);
    send('meta', { traceId: outcome.traceId, intent: outcome.intent, exactMatch: false, degraded: false, failedPaths: [], sessionId: conversation.id, cached: false });
    for (let i = 0; i < answer.length; i += 12) {
      send('delta', { delta: answer.slice(i, i + 12) });
    }
    if (citation) send('citation', citation);
    send('done', { traceId: outcome.traceId, answer, citations: citations.map((c) => c.index), insufficientEvidence: insufficient, tokens: 484, latencyMs: 28, firstByteMs: 12, firstDeltaMs: 14 });

    const stream = new ReadableStream<Uint8Array>({
      async start(controller) {
        for (const frame of frames) {
          controller.enqueue(encoder.encode(frame));
          await delay(15);
        }
        controller.close();
      },
    });
    return new HttpResponse(stream, { headers: { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-cache', 'X-Trace-Id': outcome.traceId } });
  }),
  http.get('/api/traces/:traceId', ({ params }) => {
    const trace = state.traces[String(params.traceId)];
    if (!trace) return fail(404, 'RESOURCE_NOT_FOUND', 'trace 不存在');
    return ok(trace);
  }),
  http.get('/api/traces/:traceId/context', ({ params }) => {
    const trace = state.traces[String(params.traceId)];
    if (!trace) return fail(404, 'RESOURCE_NOT_FOUND', 'trace 不存在');
    return ok(trace.stages?.context ?? { items: [], dropped: [], totalTokens: 0 });
  }),
  http.get('/api/traces/:traceId/prompt', ({ params }) => {
    const trace = state.traces[String(params.traceId)];
    if (!trace) return fail(404, 'RESOURCE_NOT_FOUND', 'trace 不存在');
    return ok(trace.prompt ?? {});
  }),
  http.post('/api/feedback', async ({ request }) => {
    const body = (await request.json()) as { traceId?: string; rating?: string; comment?: string };
    if (!body.traceId || !body.rating) return fail(400, 'VALIDATION_FAILED', 'traceId 与 rating 不能为空');
    const negative = body.rating.toUpperCase() === 'DOWN';
    const trace = state.traces[body.traceId];
    let failedSampleId: string | null = null;
    if (negative && trace) {
      failedSampleId = nextId('fs');
      const sample: FailedSample = {
        id: failedSampleId,
        trace_id: body.traceId,
        kb_id: trace.kbId,
        query: trace.query,
        answer: trace.answer ? String(trace.answer.answer ?? '') : null,
        citations: [],
        reason: body.comment || 'negative_feedback',
        created_at: new Date().toISOString(),
        promoted_question_id: null,
      };
      state.failedSamples.unshift(sample);
    }
    return ok({ feedbackId: nextId('fb'), traceId: body.traceId, rating: negative ? 'DOWN' : 'UP', failedSampleId });
  }),
  http.get('/api/conversations', ({ request }) => {
    const url = new URL(request.url);
    const kbId = url.searchParams.get('kbId');
    const user = actorOf(request);
    const list = Object.values(state.conversations)
      .filter((c) => (!kbId || c.kbId === kbId) && (!user || c.actorId === user))
      .map((c) => ({
        id: c.id,
        kbId: c.kbId,
        actorId: c.actorId,
        title: c.title || c.messages.find((m) => m.role === 'user')?.content.slice(0, 24) || '新会话',
        summary: c.summary,
        messageCount: c.messages.length,
        createdAt: c.createdAt,
        updatedAt: c.updatedAt,
      }))
      .sort((a, b) => new Date(b.updatedAt).getTime() - new Date(a.updatedAt).getTime());
    return ok(paginate(list, url));
  }),
  http.get('/api/conversations/:id', ({ params }) => {
    const conv = state.conversations[String(params.id)];
    if (!conv) return fail(404, 'RESOURCE_NOT_FOUND', '会话不存在');
    return ok({
      id: conv.id,
      kbId: conv.kbId,
      actorId: conv.actorId,
      title: conv.title || conv.messages.find((m) => m.role === 'user')?.content.slice(0, 24) || '新会话',
      summary: conv.summary,
      messages: conv.messages,
      createdAt: conv.createdAt,
      updatedAt: conv.updatedAt,
    });
  }),
  http.patch('/api/conversations/:id', async ({ request, params }) => {
    const conv = state.conversations[String(params.id)];
    if (!conv) return fail(404, 'RESOURCE_NOT_FOUND', '会话不存在');
    const body = (await request.json()) as { title?: string };
    const title = String(body.title ?? '').trim();
    if (!title) return fail(400, 'VALIDATION_FAILED', 'title 不能为空');
    conv.title = title;
    conv.updatedAt = new Date().toISOString();
    return ok({ id: conv.id, title });
  }),
  http.delete('/api/conversations/:id/messages/last', ({ params }) => {
    const id = String(params.id);
    const conv = state.conversations[id];
    if (!conv) return fail(404, 'RESOURCE_NOT_FOUND', '会话不存在');
    const removed: string[] = [];
    if (conv.messages.length > 0) {
      const last = conv.messages[conv.messages.length - 1];
      conv.messages.pop();
      removed.push(last.id);
      if (last.role === 'assistant' && conv.messages.length > 0 && conv.messages[conv.messages.length - 1].role === 'user') {
        removed.push(conv.messages.pop()!.id);
      }
    }
    conv.updatedAt = new Date().toISOString();
    return ok({ conversationId: id, deletedMessageIds: removed, deletedCount: removed.length });
  }),
  http.delete('/api/conversations/:id', ({ params }) => {
    const id = String(params.id);
    if (!state.conversations[id]) return fail(404, 'RESOURCE_NOT_FOUND', '会话不存在');
    delete state.conversations[id];
    return ok({ deleted: true, id });
  }),

  // ---------- 评测 ----------
  http.get('/api/eval/questions', ({ request }) => {
    const url = new URL(request.url);
    const version = url.searchParams.get('version');
    const kbId = url.searchParams.get('kbId');
    let list = state.evalQuestions;
    if (kbId) list = list.filter((q) => q.kbId === kbId);
    if (version) list = list.filter((q) => q.version === version);
    return ok(paginate(list, url));
  }),
  http.post('/api/eval/questions/preview', async ({ request }) => {
    const body = (await request.json()) as Record<string, unknown>;
    return ok(mockPreviewQuestion(body, state.evalQuestions));
  }),
  http.post('/api/eval/questions/preview-batch', async ({ request }) => {
    const body = (await request.json()) as { kbId?: string; questions?: Array<Record<string, unknown>> };
    const questions = body.questions ?? [];
    const seen = [...state.evalQuestions];
    const items = questions.map((q, index) => {
      const preview = mockPreviewQuestion({ ...q, kbId: body.kbId }, seen);
      seen.push({ id: `__batch_${index}`, version: 'v1', query: String(q.query ?? ''), expectedChunkIds: [], expectedDocIds: [], expectedSnippet: null, category: 'SEMANTIC', note: null, kbId: body.kbId ?? null });
      return { index, query: String(q.query ?? ''), ...preview };
    });
    return ok({
      items,
      validCount: items.filter((i) => i.valid).length,
      errorCount: items.filter((i) => !i.valid).length,
      warningCount: items.filter((i) => i.warnings.length > 0).length,
      snapshotId: MOCK_IDS.snapshot,
    });
  }),
  http.post('/api/eval/questions/suggest-chunks', async ({ request }) => {
    const body = (await request.json()) as { kbId?: string; query?: string; docId?: string; keyword?: string; sectionPath?: string; topK?: number };
    const limit = Math.max(1, Math.min(50, body.topK ?? 10));
    const docs = state.documents.filter((d) => d.kbId === body.kbId && !d.deletedAt);
    const docFilter = body.docId ? docs.filter((d) => d.id === body.docId) : docs;
    const needle = String(body.query || body.keyword || '').trim().toLowerCase();
    const chunks = docFilter.flatMap((d) => mockLeafChunks(d.id));
    const filtered = chunks.filter((c) => {
      if (body.sectionPath && (c.sectionPath || '') !== body.sectionPath) return false;
      if (!needle) return true;
      const hay = (c.content + ' ' + (c.sectionPath || '')).toLowerCase();
      if (hay.includes(needle)) return true;
      const grams = needle.length >= 2 ? Array.from({ length: needle.length - 1 }, (_, i) => needle.slice(i, i + 2)) : [needle];
      return grams.some((g) => hay.includes(g));
    });
    const scored = filtered.map((c) => {
      const hay = (c.content + ' ' + (c.sectionPath || '')).toLowerCase();
      const score = needle ? (hay.includes(needle) ? 1 : 0.5) : 0;
      return { c, score };
    });
    scored.sort((a, b) => b.score - a.score || a.c.ordinal - b.c.ordinal);
    return ok(scored.slice(0, limit).map(({ c, score }) => mockSuggestion(c, score, needle ? 'retrieval' : 'browse')));
  }),
  http.get('/api/eval/questions/outline', ({ request }) => {
    const url = new URL(request.url);
    const kbId = url.searchParams.get('kbId');
    const docs = state.documents
      .filter((d) => (!kbId || d.kbId === kbId) && !d.deletedAt)
      .map((d) => {
        const leaves = mockLeafChunks(d.id);
        const bySection = new Map<string, Chunk[]>();
        for (const c of leaves) {
          const key = (c.sectionPath || '').trim();
          const list = bySection.get(key) ?? [];
          list.push(c);
          bySection.set(key, list);
        }
        const sections = Array.from(bySection.entries()).map(([sectionPath, list]) => {
          const sorted = [...list].sort((a, b) => a.ordinal - b.ordinal);
          const first = sorted[0];
          return {
            sectionPath,
            chunkCount: sorted.length,
            chunkIds: sorted.map((c) => c.id),
            pageNo: first?.pageNo ?? null,
            ordinalStart: first?.ordinal ?? 0,
            sampleContent: (first?.content ?? '').replace(/^【[^】]*】\s*/, '').slice(0, 200),
          };
        });
        return {
          docId: d.id,
          title: d.title,
          sourceName: d.sourceName,
          revisionId: d.activeRevisionId ?? '',
          chunkCount: leaves.length,
          sectionCount: sections.length,
          sections,
        };
      });
    return ok({ snapshotId: MOCK_IDS.snapshot, docs });
  }),
  http.post('/api/eval/questions/generate', async ({ request }) => {
    const body = (await request.json()) as { kbId?: string; sections?: Array<{ docId: string; sectionPath: string }>; countPerSection?: number };
    const items: Array<Record<string, unknown>> = [];
    for (const ref of body.sections ?? []) {
      const doc = state.documents.find((d) => d.id === ref.docId);
      if (!doc) continue;
      const leaves = mockLeafChunks(doc.id).filter((c) => {
        const actual = (c.sectionPath || '').trim();
        const selected = (ref.sectionPath || '').trim();
        return selected === '' ? actual === '' : actual === selected || actual.startsWith(selected + ' > ');
      });
      if (leaves.length === 0) continue;
      const first = leaves.sort((a, b) => a.ordinal - b.ordinal)[0];
      const sectionLast = (ref.sectionPath || '').split(' > ').pop() || '';
      const cleaned = sectionLast.replace(/^Q\d+[.、:：\s-]+/i, '').trim();
      const query = cleaned.length >= 4 ? (cleaned.endsWith('?') || cleaned.endsWith('？') ? cleaned : cleaned + '？') : doc.title + '的核心内容是什么？';
      const snippet = first.content.replace(/^【[^】]*】\s*/, '').trim().slice(0, 100);
      const preview = mockPreviewQuestion({ kbId: body.kbId, query, expectedDocIds: [doc.id], expectedSnippet: snippet }, state.evalQuestions);
      items.push({
        query,
        category: 'SEMANTIC',
        expectedDocIds: [doc.id],
        expectedChunkIds: [first.id],
        expectedSnippet: snippet,
        note: 'Mock 规则草稿',
        docId: doc.id,
        docTitle: doc.title,
        sectionPath: ref.sectionPath,
        sourceChunkIds: [first.id],
        heuristic: true,
        ...preview,
      });
    }
    return ok({ items, snapshotId: MOCK_IDS.snapshot, model: 'mock-generator', fallback: false });
  }),
  http.post('/api/eval/questions', async ({ request }) => {
    const body = (await request.json()) as unknown;
    const rawList: Array<Record<string, unknown>> = [];
    let version: string | undefined;
    let kbId: string | undefined;
    if (Array.isArray(body)) rawList.push(...(body as Array<Record<string, unknown>>));
    else if (body && typeof body === 'object' && Array.isArray((body as Record<string, unknown>).questions)) {
      const obj = body as { version?: string; kbId?: string; questions: Array<Record<string, unknown>> };
      version = obj.version;
      kbId = obj.kbId;
      rawList.push(...obj.questions);
    } else if (body && typeof body === 'object') rawList.push(body as Record<string, unknown>);
    if (rawList.length === 0) return fail(400, 'VALIDATION_FAILED', '评测题内容不能为空');
    const created: EvalQuestion[] = [];
    for (const m of rawList) {
      const query = String(m.query ?? '').trim();
      if (!query) return fail(400, 'VALIDATION_FAILED', '评测题 query 不能为空');
      const q: EvalQuestion = {
        id: m.id ? String(m.id) : `q${String(state.evalQuestions.length + 1).padStart(3, '0')}-${Math.random().toString(16).slice(2, 6)}`,
        version: String(m.version ?? version ?? 'v1'),
        query,
        expectedChunkIds: Array.isArray(m.expectedChunkIds) ? m.expectedChunkIds.map(String) : [],
        expectedDocIds: Array.isArray(m.expectedDocIds) ? m.expectedDocIds.map(String) : [],
        expectedSnippet: m.expectedSnippet ? String(m.expectedSnippet) : null,
        category: String(m.category ?? 'SEMANTIC').toUpperCase(),
        note: m.note ? String(m.note) : null,
        kbId: m.kbId ? String(m.kbId) : kbId ?? null,
      };
      const idx = state.evalQuestions.findIndex((x) => x.id === q.id);
      if (idx >= 0) state.evalQuestions[idx] = q;
      else state.evalQuestions.push(q);
      created.push(q);
    }
    return ok(created);
  }),
  http.put('/api/eval/questions/:id', async ({ request, params }) => {
    const idx = state.evalQuestions.findIndex((q) => q.id === params.id);
    if (idx < 0) return fail(404, 'RESOURCE_NOT_FOUND', '评测题不存在');
    const body = (await request.json()) as Record<string, unknown>;
    const existing = state.evalQuestions[idx];
    const query = body.query === undefined ? existing.query : String(body.query).trim();
    if (!query) return fail(400, 'VALIDATION_FAILED', '评测题 query 不能为空');
    const updated: EvalQuestion = {
      ...existing,
      query,
      category: body.category ? String(body.category).toUpperCase() : existing.category,
      expectedDocIds: Array.isArray(body.expectedDocIds) ? body.expectedDocIds.map(String) : Array.isArray(body.expected_doc_ids) ? (body.expected_doc_ids as unknown[]).map(String) : existing.expectedDocIds,
      expectedChunkIds: Array.isArray(body.expectedChunkIds) ? body.expectedChunkIds.map(String) : Array.isArray(body.expected_chunk_ids) ? (body.expected_chunk_ids as unknown[]).map(String) : existing.expectedChunkIds,
      expectedSnippet: body.expectedSnippet === undefined ? existing.expectedSnippet : body.expectedSnippet ? String(body.expectedSnippet) : null,
      note: body.note === undefined ? existing.note : body.note ? String(body.note) : null,
    };
    state.evalQuestions[idx] = updated;
    return ok(updated);
  }),
  http.delete('/api/eval/questions/:id', ({ params }) => {
    const idx = state.evalQuestions.findIndex((q) => q.id === params.id);
    if (idx < 0) return fail(404, 'RESOURCE_NOT_FOUND', '评测题不存在');
    state.evalQuestions.splice(idx, 1);
    return ok({ deleted: true, id: params.id });
  }),
  http.post('/api/eval/runs', async ({ request }) => {
    const body = (await request.json()) as { kbId?: string; snapshotId?: string; evalSetVersion?: string; baselineRunId?: string };
    const kb = state.kbs.find((k) => k.id === body.kbId);
    if (!kb) return fail(404, 'RESOURCE_NOT_FOUND', '知识空间不存在');
    const snapshotId = body.snapshotId || state.snapshots[MOCK_IDS.snapshot]?.id || MOCK_IDS.snapshot;
    const previous = Array.from(state.evalRuns.values()).filter((r) => r.run.kbId === kb.id);
    const baseline = body.baselineRunId || (previous.length > 0 ? previous[previous.length - 1].run.id : 'runbaseline0000000000000000000001');
    const runId = nextId('run');
    const report = buildEvalReport(runId, kb.id, snapshotId, baseline);
    const now = new Date().toISOString();
    const run: EvalRun = {
      id: runId,
      kbId: kb.id,
      snapshotId,
      version: '1',
      evalSetVersion: body.evalSetVersion || 'v1',
      gitCommit: 'mock-commit',
      baselineRunId: baseline,
      status: 'RUNNING',
      metrics: null,
      createdAt: now,
      finishedAt: null,
    };
    state.evalRuns.set(runId, { run, startedAt: Date.now(), durationMs: 900, report });
    return HttpResponse.json({ code: 'OK', message: 'success', data: { runId, status: 'RUNNING' }, traceId: newTraceId() }, { status: 202 });
  }),
  http.get('/api/eval/runs', ({ request }) => {
    const url = new URL(request.url);
    const kbId = url.searchParams.get('kbId');
    const all = Array.from(state.evalRuns.values())
      .map((entry) => {
        if (entry.run.status === 'RUNNING' && Date.now() - entry.startedAt >= entry.durationMs) {
          entry.run.status = 'SUCCEEDED';
          entry.run.metrics = entry.report.current;
          entry.run.finishedAt = new Date().toISOString();
        }
        return entry.run;
      })
      .filter((r) => !kbId || r.kbId === kbId)
      .sort((a, b) => new Date(b.createdAt).getTime() - new Date(a.createdAt).getTime());
    return ok(paginate(all, url));
  }),
  http.get('/api/eval/runs/:id', ({ params }) => {
    const entry = state.evalRuns.get(String(params.id));
    if (!entry) return fail(404, 'RESOURCE_NOT_FOUND', '评测运行不存在');
    if (entry.run.status === 'RUNNING' && Date.now() - entry.startedAt >= entry.durationMs) {
      entry.run.status = 'SUCCEEDED';
      entry.run.metrics = entry.report.current;
      entry.run.finishedAt = new Date().toISOString();
    }
    return ok(entry.run);
  }),
  http.get('/api/eval/runs/:id/report', ({ params }) => {
    const entry = state.evalRuns.get(String(params.id));
    if (!entry) return fail(404, 'RESOURCE_NOT_FOUND', '评测运行不存在');
    if (entry.run.status === 'RUNNING' && Date.now() - entry.startedAt >= entry.durationMs) {
      entry.run.status = 'SUCCEEDED';
      entry.run.metrics = entry.report.current;
      entry.run.finishedAt = new Date().toISOString();
    }
    return ok(entry.report);
  }),
  http.post('/api/eval/runs/:id/review', async ({ request, params }) => {
    const body = (await request.json().catch(() => ({}))) as {
      questionId?: string;
      verdict?: string;
      answerCorrect?: boolean;
      citationCorrect?: boolean;
      comment?: string;
    };
    const entry = state.evalRuns.get(String(params.id));
    if (!entry) return fail(404, 'RESOURCE_NOT_FOUND', '评测运行不存在');
    const questionId = String(body.questionId ?? '').trim();
    if (!questionId) return fail(400, 'VALIDATION_FAILED', 'questionId 不能为空');
    const verdict = body.answerCorrect === true ? 'CORRECT' : body.answerCorrect === false ? 'WRONG' : body.verdict ? String(body.verdict).toUpperCase() : null;
    if (body.answerCorrect === undefined && body.citationCorrect === undefined && !verdict) {
      return fail(400, 'VALIDATION_FAILED', '至少需要提供 answerCorrect、citationCorrect 或 verdict 之一');
    }
    if (entry.report.comparison) {
      const prev = entry.report.comparison.humanReview ?? {
        reviewedCases: 0,
        answerAccuracy: makeRate(0, 0),
        citationAccuracy: makeRate(0, 0),
      };
      const reviewed = prev.reviewedCases + 1;
      const answerNum = prev.answerAccuracy.numerator + (verdict === 'CORRECT' ? 1 : 0);
      const answerDen = prev.answerAccuracy.denominator + (verdict ? 1 : 0);
      const citNum = prev.citationAccuracy.numerator + (body.citationCorrect === true ? 1 : 0);
      const citDen = prev.citationAccuracy.denominator + (body.citationCorrect !== undefined ? 1 : 0);
      entry.report.comparison.humanReview = {
        reviewedCases: reviewed,
        answerAccuracy: makeRate(answerNum, answerDen),
        citationAccuracy: makeRate(citNum, citDen),
      };
    }
    return ok({
      updated: 1,
      questionId,
      verdict,
      answerCorrect: body.answerCorrect ?? (verdict ? verdict === 'CORRECT' : undefined),
      citationCorrect: body.citationCorrect,
      comment: body.comment ?? null,
    });
  }),
  http.get('/api/eval/failed-samples', ({ request }) => {
    const url = new URL(request.url);
    const kbId = url.searchParams.get('kbId');
    return ok(paginate(state.failedSamples.filter((s) => !kbId || s.kb_id === kbId), url));
  }),
  http.post('/api/eval/failed-samples/promote', async ({ request }) => {
    const body = (await request.json().catch(() => ({}))) as { ids?: string[] };
    const ids = body.ids && body.ids.length > 0 ? new Set(body.ids) : null;
    const created: EvalQuestion[] = [];
    for (const sample of state.failedSamples.filter((s) => !s.promoted_question_id && (!ids || ids.has(s.id)))) {
      const q: EvalQuestion = {
        id: `q${String(state.evalQuestions.length + 1).padStart(3, '0')}`,
        version: 'v1',
        query: sample.query,
        expectedChunkIds: [],
        expectedDocIds: [],
        expectedSnippet: null,
        category: 'SEMANTIC',
        note: `promoted_from_failed_sample:${sample.id}`,
      };
      state.evalQuestions.push(q);
      sample.promoted_question_id = q.id;
      created.push(q);
    }
    return ok(created);
  }),

  // ---------- 运维 / 审核 / 审计 ----------
  http.post('/api/reconcile', async ({ request }) => {
    const body = (await request.json().catch(() => ({}))) as { kbId?: string };
    const run = { id: nextId('rec'), kb_id: body.kbId ?? null, status: 'CLOSED', started_at: new Date().toISOString(), finished_at: new Date().toISOString(), diff_count: 0 };
    state.reconcileRuns.unshift(run);
    return HttpResponse.json({ code: 'OK', message: 'success', data: { runId: run.id, status: 'RUNNING' }, traceId: newTraceId() }, { status: 202 });
  }),
  http.get('/api/reconcile/diffs', ({ request }) => ok(paginate(state.reconcileDiffs, new URL(request.url)))),
  http.get('/api/reconcile/history', ({ request }) => ok(paginate(state.reconcileRuns, new URL(request.url)))),
  http.get('/api/reconcile/runs/:id/diffs', ({ params }) => ok(state.reconcileDiffs.filter((d) => d.run_id === params.id))),
  http.post('/api/reconcile/diffs/:id/repair', ({ request, params }) => {
    const diff = state.reconcileDiffs.find((d) => d.id === params.id);
    if (!diff) return fail(404, 'RESOURCE_NOT_FOUND', '对账差异不存在');
    if (diff.status === 'REPAIRED') return ok({ diffId: diff.id, repaired: true, alreadyRepaired: true });
    diff.status = 'REPAIRED';
    diff.repaired_at = new Date().toISOString();
    audit(request, diff.document_id, 'RECONCILE_REPAIR', { diffId: diff.id, storeType: diff.store_type });
    return ok({ diffId: diff.id, storeType: diff.store_type, kbId: MOCK_IDS.kb, snapshotId: MOCK_IDS.snapshot, delivered: true, repaired: true, eventId: nextId('evt') });
  }),
  http.post('/api/reconcile/diffs/ignore-batch', async ({ request }) => {
    const body = (await request.json()) as { ids?: string[]; note?: string };
    const results = (body.ids ?? []).map((id) => {
      const diff = state.reconcileDiffs.find((d) => d.id === id);
      if (!diff) return { diffId: id, status: 'ERROR', error: '对账差异不存在' };
      if (diff.status === 'IGNORED') return { diffId: id, status: 'IGNORED' };
      if (diff.status !== 'OPEN') return { diffId: id, status: 'ERROR', error: '仅待修复差异可忽略' };
      diff.status = 'IGNORED';
      audit(request, diff.document_id, 'IGNORE_DIFF', { diffId: diff.id, storeType: diff.store_type, note: body.note?.trim() || null });
      return { diffId: id, status: 'IGNORED' };
    });
    return ok({ total: results.length, ignored: results.filter((r) => r.status === 'IGNORED').length, results });
  }),
  http.post('/api/reconcile/diffs/:id/ignore', async ({ request, params }) => {
    const diff = state.reconcileDiffs.find((d) => d.id === params.id);
    if (!diff) return fail(404, 'RESOURCE_NOT_FOUND', '对账差异不存在');
    if (diff.status === 'IGNORED') return ok({ diffId: diff.id, ignored: true, alreadyIgnored: true, status: 'IGNORED' });
    if (diff.status !== 'OPEN') return fail(409, 'BUILD_STATE_INVALID', '仅待修复差异可忽略');
    const body = (await request.json().catch(() => ({}))) as { note?: string };
    diff.status = 'IGNORED';
    audit(request, diff.document_id, 'IGNORE_DIFF', { diffId: diff.id, storeType: diff.store_type, note: body.note?.trim() || null });
    return ok({ diffId: diff.id, ignored: true, status: 'IGNORED', storeType: diff.store_type, snapshotId: MOCK_IDS.snapshot });
  }),
  http.get('/api/dead-letters', ({ request }) => ok(paginate(state.deadLetters, new URL(request.url)))),
  http.get('/api/dead-letters/stats', () => {
    const byEventType: Record<string, number> = {};
    const byReasonCategory: Record<string, number> = {};
    for (const d of state.deadLetters) {
      const type = d.event_type || 'UNKNOWN';
      byEventType[type] = (byEventType[type] || 0) + 1;
      if (!d.resolved_at) {
        const r = (d.reason || '').toLowerCase();
        const cat = r.includes('timeout') || r.includes('timed out') ? 'TIMEOUT'
          : r.includes('http 4') || r.includes('validation') ? 'CLIENT_ERROR'
          : r.includes('http 5') ? 'SERVER_ERROR'
          : r.includes('connect') || r.includes('refused') || r.includes('unavailable') ? 'DEPENDENCY_UNAVAILABLE'
          : 'OTHER';
        byReasonCategory[cat] = (byReasonCategory[cat] || 0) + 1;
      }
    }
    return ok({ total: state.deadLetters.length, unresolved: state.deadLetters.filter((d) => !d.resolved_at).length, byEventType, byReasonCategory });
  }),
  http.post('/api/dead-letters/redrive-batch', async ({ request }) => {
    const body = (await request.json()) as { ids?: string[] };
    const results = (body.ids ?? []).map((id) => {
      const dl = state.deadLetters.find((d) => d.id === id);
      if (!dl) return { deadLetterId: id, status: 'ERROR', delivered: false, error: '死信不存在' };
      if (dl.resolved_at) return { deadLetterId: id, status: 'ERROR', delivered: false, error: '死信已处理' };
      dl.resolved_at = new Date().toISOString();
      dl.resolution = `REDRIVEN:${actorOf(request) ?? 'alice'}`;
      return { deadLetterId: id, status: 'SENT', delivered: true };
    });
    return ok({ total: results.length, delivered: results.filter((r) => r.delivered).length, results });
  }),
  http.post('/api/dead-letters/:id/redrive', ({ request, params }) => {
    const dl = state.deadLetters.find((d) => d.id === params.id);
    if (!dl) return fail(404, 'RESOURCE_NOT_FOUND', '死信不存在');
    if (dl.resolved_at) return fail(409, 'BUILD_STATE_INVALID', '死信已处理');
    dl.resolved_at = new Date().toISOString();
    dl.resolution = `REDRIVEN:${actorOf(request) ?? 'alice'}`;
    return ok({ deadLetterId: dl.id, delivered: true });
  }),
  http.post('/api/dead-letters/dismiss-batch', async ({ request }) => {
    const body = (await request.json()) as { ids?: string[]; note?: string };
    const results = (body.ids ?? []).map((id) => {
      const dl = state.deadLetters.find((d) => d.id === id);
      if (!dl) return { deadLetterId: id, status: 'ERROR', error: '死信不存在' };
      if (dl.resolved_at) return { deadLetterId: id, status: 'ERROR', error: '死信已处理' };
      dl.resolved_at = new Date().toISOString();
      const base = `DISMISSED:${actorOf(request) ?? 'alice'}`;
      dl.resolution = body.note?.trim() ? `${base}:${body.note.trim()}`.slice(0, 255) : base;
      audit(request, null, 'DISMISS', { deadLetterId: dl.id, eventId: dl.event_id, note: body.note?.trim() || null });
      return { deadLetterId: id, status: 'DISMISSED' };
    });
    return ok({ total: results.length, dismissed: results.filter((r) => r.status === 'DISMISSED').length, results });
  }),
  http.post('/api/dead-letters/:id/dismiss', async ({ request, params }) => {
    const dl = state.deadLetters.find((d) => d.id === params.id);
    if (!dl) return fail(404, 'RESOURCE_NOT_FOUND', '死信不存在');
    if (dl.resolved_at) return fail(409, 'BUILD_STATE_INVALID', '死信已处理');
    const body = (await request.json().catch(() => ({}))) as { note?: string };
    dl.resolved_at = new Date().toISOString();
    const base = `DISMISSED:${actorOf(request) ?? 'alice'}`;
    dl.resolution = body.note?.trim() ? `${base}:${body.note.trim()}`.slice(0, 255) : base;
    audit(request, null, 'DISMISS', { deadLetterId: dl.id, eventId: dl.event_id, note: body.note?.trim() || null });
    return ok({ deadLetterId: dl.id, eventId: dl.event_id, status: 'DISMISSED', resolution: dl.resolution });
  }),
  http.get('/api/dead-letters/patrols', ({ request }) => {
    const limit = Number(new URL(request.url).searchParams.get('limit') ?? 20);
    return ok(state.patrols.slice(0, limit));
  }),
  http.post('/api/dead-letters/patrol', () => {
    const record = { id: nextId('patrol'), run_at: new Date().toISOString(), unresolved_count: state.deadLetters.filter((d) => !d.resolved_at).length, redriven_count: 0, note: 'manual patrol' };
    state.patrols.unshift(record);
    return ok(record);
  }),
  http.get('/api/review-tasks', ({ request }) => {
    const url = new URL(request.url);
    const status = url.searchParams.get('status');
    const type = url.searchParams.get('type');
    const list = state.reviewTasks.filter((t) => (!status || t.status === status) && (!type || t.type === type));
    return ok(paginate(list, url));
  }),
  http.post('/api/review-tasks/:id', async ({ request, params }) => {
    const task = state.reviewTasks.find((t) => t.id === params.id);
    if (!task) return fail(404, 'RESOURCE_NOT_FOUND', '复核任务不存在');
    if (task.status === 'RESOLVED') return fail(409, 'BUILD_STATE_INVALID', '复核任务已处理');
    const body = (await request.json()) as { decision?: string; comment?: string };
    const decision = String(body.decision ?? '').toUpperCase();
    if (decision !== 'APPROVE' && decision !== 'REJECT') return fail(400, 'VALIDATION_FAILED', 'decision 只能为 APPROVE 或 REJECT');
    task.status = 'RESOLVED';
    task.decision = decision === 'APPROVE' ? 'APPROVED' : 'REJECTED';
    task.operator = actorOf(request) ?? 'alice';
    task.comment = body.comment ?? null;
    task.resolvedAt = new Date().toISOString();
    audit(request, null, 'UPDATE', { reviewTaskId: task.id, decision: task.decision });
    return ok(task as ReviewTask);
  }),
  http.get('/api/audit-logs', ({ request }) => {
    const url = new URL(request.url);
    const docId = url.searchParams.get('docId');
    const changeType = url.searchParams.get('changeType');
    const operator = url.searchParams.get('operator');
    const traceId = url.searchParams.get('traceId');
    const from = url.searchParams.get('from');
    const to = url.searchParams.get('to');
    const list = state.auditLogs.filter((a) => {
      if (docId && a.doc_id !== docId) return false;
      if (changeType && a.change_type !== changeType) return false;
      if (operator && a.operator !== operator) return false;
      if (traceId && a.trace_id !== traceId) return false;
      if (from && new Date(a.timestamp).getTime() < new Date(from).getTime()) return false;
      if (to && new Date(a.timestamp).getTime() > new Date(to).getTime()) return false;
      return true;
    });
    return ok(paginate(list, url));
  }),
  http.get('/api/index/health', () =>
    ok({ generatedAt: new Date().toISOString(), counts: { missing: 0, stale: 0, versionMismatch: 0 }, healthy: true, missing: [], stale: [], versionMismatch: [] }),
  ),
  http.post('/api/index/rebuild', async ({ request }) => {
    const body = (await request.json().catch(() => ({}))) as { kbId?: string; documentId?: string; snapshotId?: string; store?: string };
    if (body.store) {
      if (!body.snapshotId) return fail(400, 'VALIDATION_FAILED', '按存储定向重建需要 snapshotId');
      const snap = state.snapshots[body.snapshotId];
      if (!snap) return fail(404, 'RESOURCE_NOT_FOUND', '快照不存在');
      return ok({ snapshotId: body.snapshotId, kbId: snap.kbId, store: body.store.toUpperCase(), rebuilt: true, eventId: body.store.toUpperCase() === 'GRAPH' ? nextId('evt') : undefined });
    }
    const kbId = body.kbId ?? state.documents.find((d) => d.id === body.documentId)?.kbId ?? MOCK_IDS.kb;
    const build = startBuildTask(kbId);
    return HttpResponse.json({ code: 'OK', message: 'success', data: { buildTaskId: build.task.id }, traceId: newTraceId() }, { status: 202 });
  }),
  http.get('/api/metrics/summary', () => {
    const activeQueries = Object.values(state.traces);
    return ok({
      generatedAt: new Date().toISOString(),
      kbId: null,
      qa: {
        queriesLast5m: activeQueries.length,
        retrievalHitRate: makeRate(Math.max(0, activeQueries.length - 1), activeQueries.length),
        avgLatencyMs: activeQueries.length > 0 ? 28 : null,
        citationAccuracy: 0.9,
        humanReviewedCases: 3,
        negativeFeedbackRate: makeRate(state.failedSamples.length, Math.max(1, activeQueries.length)),
      },
      index: {
        dlqSize: state.deadLetters.filter((d) => !d.resolved_at).length,
        pendingOutbox: 0,
        staleDocsCount: 0,
        indexSuccessRate: 1,
        partialIndexCount: new Set(state.reconcileDiffs.filter((d) => d.status === 'OPEN' && d.document_id && d.revision_id).map((d) => `${d.document_id}:${d.revision_id}`)).size,
        aclMismatchCount: 0,
      },
    });
  }),
  http.get('/api/metrics/timeseries', ({ request }) => {
    const url = new URL(request.url);
    const metric = url.searchParams.get('metric') || 'queries';
    const minutes = Number(url.searchParams.get('minutes') ?? 60);
    const bucketSeconds = Number(url.searchParams.get('bucketSeconds') ?? 60);
    const now = Date.now();
    const buckets = Math.max(2, Math.min(12, Math.floor((minutes * 60) / bucketSeconds)));
    const points = Array.from({ length: buckets }, (_, i) => {
      const time = new Date(now - (buckets - 1 - i) * bucketSeconds * 1000).toISOString();
      const base = metric === 'latencyMs' ? 28 + (i % 3) * 4 : metric === 'hitRate' ? 0.9 + (i % 2) * 0.04 : metric === 'negativeFeedback' ? i % 2 : 2 + (i % 4);
      return { time, count: 2 + (i % 3), value: Number(base.toFixed(4)) };
    });
    return ok({ metric, kbId: url.searchParams.get('kbId'), minutes, bucketSeconds, points });
  }),
  http.get('/api/observability/alerts/prometheus', () =>
    new HttpResponse(
      [
        'groups:',
        '  - name: kb-qa-system',
        '    rules:',
        '      - alert: IndexLagHigh',
        '        expr: index_lag_seconds > 300',
        '      - alert: DlqNotEmpty',
        '        expr: dlq_size > 0',
        '      - alert: IndexSuccessRateLow',
        '        expr: index_success_rate < 0.99',
        '      - alert: RetrievalHitRateLow',
        '        expr: retrieval_hit_rate_at_k < 0.8',
        '      - alert: AnswerLatencyP99High',
        '        expr: histogram_quantile(0.99, sum(rate(answer_latency_seconds_bucket[5m])) by (le)) > 8',
        '      - alert: CitationAccuracyLow',
        '        expr: citation_accuracy < 0.85',
        '      - alert: NegativeFeedbackHigh',
        '        expr: negative_feedback_rate > 0.1',
      ].join('\n'),
      { headers: { 'Content-Type': 'text/plain;charset=UTF-8' } },
    ),
  ),
  http.get('/actuator/prometheus', () =>
    new HttpResponse(
      [
        '# TYPE index_lag_seconds gauge',
        'index_lag_seconds 12',
        'source_to_queue_lag_seconds 0',
        'queue_to_index_lag_seconds 0',
        'failed_updates_total 0',
        'dlq_size 0',
        'stale_docs_count 0',
        'index_success_rate 1',
        'partial_index_count 0',
        'acl_mismatch_count 0',
        'retrieval_hit_rate_at_k{k="10"} 0.92',
        'citation_accuracy 0.9',
        'negative_feedback_rate 0.02',
        'answer_latency_seconds_bucket{le="0.05"} 3',
        'answer_latency_seconds_bucket{le="0.1"} 5',
        'answer_latency_seconds_bucket{le="+Inf"} 5',
        'answer_latency_seconds_sum 0.4',
        'answer_latency_seconds_count 5',
        'first_token_seconds_bucket{le="0.05"} 5',
        'first_token_seconds_bucket{le="+Inf"} 5',
        'first_token_seconds_sum 0.1',
        'first_token_seconds_count 5',
      ].join('\n'),
      { headers: { 'Content-Type': 'text/plain;charset=UTF-8' } },
    ),
  ),

  // ---------- 图谱 ----------
  http.get('/api/graph/overview', ({ request }) => {
    const url = new URL(request.url);
    const kbId = url.searchParams.get('kbId');
    const maxNodes = Number(url.searchParams.get('maxNodes') ?? 300);
    const maxEdges = Number(url.searchParams.get('maxEdges') ?? 800);
    const allNodes = state.entities.filter((e) => e.kbId === kbId);
    const allEdges = state.relations.filter((r) => r.kbId === kbId && r.reviewStatus === 'APPROVED');
    const degree = new Map<string, number>();
    allEdges.forEach((r) => {
      degree.set(r.sourceId, (degree.get(r.sourceId) ?? 0) + 1);
      degree.set(r.targetId, (degree.get(r.targetId) ?? 0) + 1);
    });
    const ordered = [...allNodes].sort((a, b) => (degree.get(b.id) ?? 0) - (degree.get(a.id) ?? 0) || a.canonicalName.localeCompare(b.canonicalName));
    const chosen = ordered.slice(0, Math.min(maxNodes, ordered.length));
    const included = new Set(chosen.map((n) => n.id));
    const edges = allEdges
      .filter((r) => included.has(r.sourceId) && included.has(r.targetId))
      .slice(0, maxEdges)
      .map((r) => ({ id: r.relationId, relationId: r.relationId, sourceId: r.sourceId, targetId: r.targetId, type: r.type, confidence: r.confidence, reviewStatus: r.reviewStatus }));
    return ok({
      kbId,
      totalEntities: allNodes.length,
      totalRelations: allEdges.length,
      truncated: chosen.length < allNodes.length || edges.length < allEdges.length,
      nodes: chosen.map((n) => ({ id: n.id, canonicalName: n.canonicalName, type: n.type, aliases: n.aliases, degree: degree.get(n.id) ?? 0 })),
      edges,
    });
  }),
  http.get('/api/graph/relations', ({ request }) => {
    const url = new URL(request.url);
    const kbId = url.searchParams.get('kbId');
    const q = (url.searchParams.get('q') ?? '').trim().toLowerCase();
    const type = (url.searchParams.get('type') ?? '').trim().toUpperCase();
    const reviewStatus = (url.searchParams.get('reviewStatus') ?? '').trim().toUpperCase();
    const list = state.relations
      .filter((r) => r.kbId === kbId)
      .filter((r) => !type || r.type.toUpperCase() === type)
      .filter((r) => !reviewStatus || r.reviewStatus.toUpperCase() === reviewStatus)
      .map((r) => relationSummary(r))
      .filter((r) => !q || `${r.sourceName} ${r.targetName} ${r.type} ${r.id}`.toLowerCase().includes(q))
      .sort((a, b) => a.id.localeCompare(b.id));
    return ok(paginate(list, url));
  }),
  http.get('/api/graph/merges', () => ok([])),
  http.get('/api/graph/relations/:id', ({ params }) => {
    const r = state.relations.find((x) => x.relationId === params.id);
    if (!r) return fail(404, 'RESOURCE_NOT_FOUND', '关系不存在');
    const source = state.entities.find((e) => e.id === r.sourceId);
    const target = state.entities.find((e) => e.id === r.targetId);
    const found = r.sourceChunkId ? findChunk(r.sourceChunkId) : null;
    return ok({
      ...relationSummary(r),
      sourceEntity: source ? { id: source.id, canonicalName: source.canonicalName, type: source.type, aliases: source.aliases } : undefined,
      targetEntity: target ? { id: target.id, canonicalName: target.canonicalName, type: target.type, aliases: target.aliases } : undefined,
      sourceChunk: found
        ? { id: found.chunk.id, documentId: found.doc.id, sectionPath: found.chunk.sectionPath, pageNo: found.chunk.pageNo, content: found.chunk.content }
        : undefined,
    });
  }),
  http.get('/api/graph/entities', ({ request }) => {
    const kbId = new URL(request.url).searchParams.get('kbId');
    return ok(state.entities.filter((e) => e.kbId === kbId));
  }),
  http.get('/api/graph/entities/:id/neighbors', ({ request, params }) => {
    const kbId = new URL(request.url).searchParams.get('kbId');
    const entity = state.entities.find((e) => e.id === params.id);
    if (!entity) return fail(404, 'GRAPH_ENTITY_NOT_FOUND', '实体不存在');
    const view = { id: entity.id, canonicalName: entity.canonicalName, type: entity.type, aliases: entity.aliases };
    const relations = state.relations
      .filter((r) => r.kbId === kbId && (r.sourceId === entity.id || r.targetId === entity.id))
      .map((r) => relationView(r, entity.id));
    return ok({ entity: view, neighbors: relations });
  }),
  http.get('/api/graph/entities/:id/expand', ({ request, params }) => {
    const url = new URL(request.url);
    const kbId = url.searchParams.get('kbId');
    const hops = Number(url.searchParams.get('hops') ?? 1);
    if (hops < 1 || hops > 3) return fail(400, 'GRAPH_HOPS_EXCEEDED', `跳数 ${hops} 超过上限 3`);
    const root = state.entities.find((e) => e.id === params.id);
    if (!root) return fail(404, 'GRAPH_ENTITY_NOT_FOUND', '实体不存在');
    const depth = new Map<string, number>([[root.id, 0]]);
    const queue = [root.id];
    const edges = new Map<string, ReturnType<typeof relationView>>();
    while (queue.length > 0) {
      const cur = queue.shift() as string;
      const d = depth.get(cur) ?? 0;
      if (d >= hops) continue;
      for (const r of state.relations.filter((x) => x.kbId === kbId && (x.sourceId === cur || x.targetId === cur))) {
        edges.set(r.relationId, relationView(r, cur));
        const next = r.sourceId === cur ? r.targetId : r.sourceId;
        if (!depth.has(next)) {
          depth.set(next, d + 1);
          queue.push(next);
        }
      }
    }
    const nodes = Array.from(depth.entries())
      .map(([id, dep]) => {
        const e = state.entities.find((x) => x.id === id);
        return e ? { id: e.id, canonicalName: e.canonicalName, type: e.type, aliases: e.aliases, depth: dep } : null;
      })
      .filter(Boolean);
    return ok({ root: root.id, hops, maxHops: 3, nodes, edges: Array.from(edges.values()) });
  }),
  http.get('/api/graph/path', ({ request }) => {
    const url = new URL(request.url);
    const kbId = url.searchParams.get('kbId');
    const from = url.searchParams.get('from');
    const to = url.searchParams.get('to');
    const fromEntity = state.entities.find((e) => e.id === from);
    const toEntity = state.entities.find((e) => e.id === to);
    if (!fromEntity || !toEntity) return fail(404, 'GRAPH_ENTITY_NOT_FOUND', '实体不存在');
    const direct = state.relations.find((r) => r.kbId === kbId && ((r.sourceId === from && r.targetId === to) || (r.sourceId === to && r.targetId === from)));
    if (direct) {
      const nodes = [fromEntity, toEntity].map((e) => ({ id: e.id, canonicalName: e.canonicalName, type: e.type, aliases: e.aliases }));
      return ok({ found: true, nodes, edges: [relationView(direct, fromEntity.id)] });
    }
    return ok({ found: false, nodes: [], edges: [] });
  }),
  http.get('/api/graph/quality', ({ request }) => {
    const url = new URL(request.url);
    const kbId = url.searchParams.get('kbId') ?? MOCK_IDS.kb;
    const requested = Number(url.searchParams.get('sampleSize') ?? 20) || 20;
    const entities = state.entities.filter((e) => e.kbId === kbId).slice(0, requested);
    const relations = state.relations.filter((r) => r.kbId === kbId).slice(0, requested);
    const annotations = Object.entries(state.graphAnnotations)
      .filter(([key]) => key.startsWith(`${kbId}|`))
      .map(([, a]) => a);
    const entityAnn = entities.map((e) => annotations.find((a) => a.targetType === 'ENTITY' && a.targetId === e.id)).filter(Boolean);
    const relationAnn = relations.map((r) => annotations.find((a) => a.targetType === 'RELATION' && a.targetId === r.relationId)).filter(Boolean);
    const humanAnnotated = entityAnn.length > 0 || relationAnn.length > 0;
    const entityCorrect = humanAnnotated ? entityAnn.filter((a) => a?.verdict === 'CORRECT').length : entities.length;
    const relationCorrect = humanAnnotated ? relationAnn.filter((a) => a?.verdict === 'CORRECT').length : relations.length;
    const directionErrors = humanAnnotated
      ? relationAnn.filter((a) => a?.directionCorrect === false || a?.direction_correct === false).length
      : 0;
    return ok({
      sampleSize: requested,
      entitySampleSize: entities.length,
      relationSampleSize: relations.length,
      source: humanAnnotated ? 'human' : 'auto',
      humanAnnotated,
      entityAnnotatedCount: entityAnn.length,
      relationAnnotatedCount: relationAnn.length,
      entityAccuracy: makeRate(entityCorrect, entities.length),
      relationAccuracy: makeRate(relationCorrect, relations.length),
      directionErrorRate: makeRate(directionErrors, relations.length),
      directionErrorRelationIds: relationAnn.filter((a) => a?.directionCorrect === false).map((a) => a?.targetId as string),
    });
  }),
  http.get('/api/graph/quality/samples', ({ request }) => {
    const url = new URL(request.url);
    const kbId = url.searchParams.get('kbId') ?? MOCK_IDS.kb;
    const requested = Number(url.searchParams.get('sampleSize') ?? 20) || 20;
    const annotationOf = (type: string, id: string) => state.graphAnnotations[`${kbId}|${type}|${id}`] ?? null;
    const entities = state.entities
      .filter((e) => e.kbId === kbId)
      .slice(0, requested)
      .map((e) => ({
        targetType: 'ENTITY',
        targetId: e.id,
        canonicalName: e.canonicalName,
        type: e.type,
        aliases: e.aliases,
        annotation: annotationOf('ENTITY', e.id),
      }));
    const relations = state.relations
      .filter((r) => r.kbId === kbId)
      .slice(0, requested)
      .map((r) => ({
        targetType: 'RELATION',
        targetId: r.relationId,
        sourceId: r.sourceId,
        targetEntityId: r.targetId,
        sourceName: state.entities.find((e) => e.id === r.sourceId)?.canonicalName ?? null,
        targetName: state.entities.find((e) => e.id === r.targetId)?.canonicalName ?? null,
        relationType: r.type,
        confidence: r.confidence,
        sourceChunkId: r.sourceChunkId,
        annotation: annotationOf('RELATION', r.relationId),
      }));
    return ok({ kbId, sampleSize: requested, entitySampleSize: entities.length, relationSampleSize: relations.length, entities, relations });
  }),
  http.post('/api/graph/quality/annotations', async ({ request }) => {
    const url = new URL(request.url);
    const kbId = url.searchParams.get('kbId') ?? MOCK_IDS.kb;
    const body = (await request.json()) as { annotations?: Array<Record<string, unknown>> };
    let saved = 0;
    const errors: string[] = [];
    for (const a of body.annotations ?? []) {
      const targetType = String(a.targetType ?? '').toUpperCase();
      const targetId = String(a.targetId ?? '');
      const verdict = String(a.verdict ?? '').toUpperCase();
      if (!['ENTITY', 'RELATION'].includes(targetType) || !targetId || !['CORRECT', 'INCORRECT'].includes(verdict)) {
        errors.push(`无效的标注: ${targetId}`);
        continue;
      }
      state.graphAnnotations[`${kbId}|${targetType}|${targetId}`] = {
        targetType,
        targetId,
        verdict,
        directionCorrect: typeof a.directionCorrect === 'boolean' ? a.directionCorrect : undefined,
        direction_correct: typeof a.directionCorrect === 'boolean' ? a.directionCorrect : undefined,
        updatedAt: new Date().toISOString(),
      };
      saved++;
    }
    return ok({ saved, errors });
  }),
  http.post('/api/graph/merges/:id/rollback', ({ params }) => ok({ mergeId: params.id, rolledBack: true })),
  http.get('/api/structured-query/tables', () =>
    ok([{ id: 'mock-table', documentId: MOCK_IDS.policyDoc, revisionId: (state.revisions[MOCK_IDS.policyDoc] ?? [])[0]?.id ?? 'rev', sheetName: '示例', columns: ['区域', '收入'], rowCount: 1, unit: '万元' }]),
  ),
  http.get('/api/search/global', ({ request }) => {
    const url = new URL(request.url);
    const q = (url.searchParams.get('q') ?? '').trim();
    const lower = q.toLowerCase();
    const kbName = (kbId: string) => state.kbs.find((k) => k.id === kbId)?.name ?? kbId;
    const documents: Array<Record<string, unknown>> = [];
    const chunks: Array<Record<string, unknown>> = [];
    for (const doc of state.documents) {
      if (doc.title.toLowerCase().includes(lower) || (doc.sourceName ?? '').toLowerCase().includes(lower)) {
        documents.push({ kbId: doc.kbId, kbName: kbName(doc.kbId), docId: doc.id, title: doc.title, fileType: doc.fileType, sourceName: doc.sourceName });
      }
      for (const c of state.chunks[doc.id] ?? []) {
        if (q && c.content.toLowerCase().includes(lower)) {
          chunks.push({ kbId: doc.kbId, kbName: kbName(doc.kbId), docId: doc.id, docTitle: doc.title, chunkId: c.id, ordinal: c.ordinal, sectionPath: c.sectionPath, snippet: c.content.slice(0, 120) });
        }
      }
    }
    return ok({ query: q, documents: documents.slice(0, 8), chunks: chunks.slice(0, 8) });
  }),
  http.post('/api/structured-query', async ({ request }) => {
    const body = (await request.json()) as { kbId?: string };
    return ok({ kbId: body.kbId, tableId: 'mock-table', sheetName: '示例', unit: '万元', columns: ['区域', '收入'], rows: [{ 区域: '华东', 收入: 1200 }], limited: false });
  }),
];

function relationSummary(r: MockRelation) {
  return {
    id: r.relationId,
    kbId: r.kbId,
    sourceId: r.sourceId,
    targetId: r.targetId,
    sourceName: state.entities.find((e) => e.id === r.sourceId)?.canonicalName ?? null,
    targetName: state.entities.find((e) => e.id === r.targetId)?.canonicalName ?? null,
    type: r.type,
    direction: 'OUTGOING',
    sourceChunkId: r.sourceChunkId,
    confidence: r.confidence,
    reviewStatus: r.reviewStatus,
    extractionChannel: r.channel,
    snapshotId: MOCK_IDS.snapshot,
    createdAt: '2026-12-01T08:00:00Z',
    updatedAt: '2026-12-01T08:00:00Z',
  };
}

function relationView(r: MockRelation, fromEntityId: string) {
  const outgoing = r.sourceId === fromEntityId;
  const otherId = outgoing ? r.targetId : r.sourceId;
  const other = state.entities.find((e) => e.id === otherId);
  return {
    relationId: r.relationId,
    type: r.type,
    sourceId: r.sourceId,
    targetId: r.targetId,
    sourceChunkId: r.sourceChunkId,
    confidence: r.confidence,
    reviewStatus: r.reviewStatus,
    channel: r.channel,
    direction: outgoing ? 'OUTGOING' : 'INCOMING',
    neighbor: other ? { id: other.id, canonicalName: other.canonicalName, type: other.type, aliases: other.aliases } : undefined,
  };
}

function ensureConversation(sessionId: string | undefined, kbId: string, request: Request) {
  if (sessionId && state.conversations[sessionId]) return state.conversations[sessionId];
  const id = nextId('conv');
  const now = new Date().toISOString();
  const conv: MockConversation = { id, kbId, actorId: actorOf(request) ?? 'alice', title: null, messages: [], createdAt: now, updatedAt: now, summary: null };
  state.conversations[id] = conv;
  return conv;
}

// ---------- 构建模拟 ----------

const BUILD_STAGES = ['PARSE', 'CHUNK', 'EMBED', 'INDEX', 'GRAPH', 'EVAL'] as const;
const STAGE_DURATION_MS = 450;

function startBuildTask(kbId: string, mode = 'INCREMENTAL') {
  const snapshotId = nextId('snap');
  const taskId = nextId('build');
  const now = new Date().toISOString();
  const task: BuildTask = {
    id: taskId,
    kbId,
    snapshotId,
    mode,
    status: 'RUNNING',
    stage: 'PARSE',
    checkpoint: { completed: [], stageData: {}, docRevisions: {}, lastCompletedStage: undefined, lastFailedStage: undefined },
    errorCode: null,
    errorMessage: null,
    createdBy: 'alice',
    createdAt: now,
    updatedAt: now,
  };
  state.builds.set(taskId, { task, startedAt: Date.now(), snapshotId });
  state.snapshots[snapshotId] = { id: snapshotId, kbId, status: 'BUILDING', taskId, createdAt: now };
  return state.builds.get(taskId) as { task: BuildTask; startedAt: number; snapshotId: string };
}

function refreshBuild(build: { task: BuildTask; startedAt: number; snapshotId: string }) {
  const elapsed = Date.now() - build.startedAt;
  const total = STAGE_DURATION_MS * BUILD_STAGES.length;
  if (elapsed >= total) {
    if (build.task.status !== 'SUCCEEDED') {
      const docs = state.documents.filter((d) => d.kbId === build.task.kbId);
      let totalChunks = 0;
      for (const doc of docs) {
        const revs = state.revisions[doc.id] ?? [];
        const latest = revs[revs.length - 1];
        if (latest) {
          doc.activeRevisionId = latest.id;
          doc.indexedAt = new Date().toISOString();
          doc.indexRevisionId = latest.id;
          doc.indexSnapshotId = build.snapshotId;
          doc.updatedAt = new Date().toISOString();
          latest.status = 'BUILT';
          totalChunks += (state.chunks[doc.id] ?? []).length;
        }
      }
      build.task.status = 'SUCCEEDED';
      build.task.stage = 'EVAL';
      build.task.updatedAt = new Date().toISOString();
      const evalInfo = {
        passed: true,
        reason: null,
        metrics: {
          evalRunId: 'mock-eval-run',
          retrieval: { recallAtK: makeRate(3, 3), hitRateAtK: makeRate(3, 3) },
          generation: { faithfulness: makeRate(3, 3), citationAccuracy: makeRate(3, 3) },
          gate: { passed: true, reasons: [], thresholds: { minRecallAtK: 0.8, minFaithfulness: 0.75, minCitationAccuracy: 0.85 } },
        },
      };
      build.task.checkpoint = {
        completed: [...BUILD_STAGES],
        docRevisions: Object.fromEntries(docs.map((d) => [d.id, d.activeRevisionId ?? ''])),
        stageData: {
          parse: { documents: docs.length, reparsed: docs.length, skipped: 0 },
          chunk: { chunks: totalChunks, rechunkedDocuments: docs.length, reusedDocuments: 0 },
          embed: { embedded: totalChunks, batches: Math.ceil(totalChunks / 16), version: 'local-hash-embed@1' },
          index: { snapshotId: build.snapshotId, documents: docs.length },
          graph: { entities: state.entities.length, relations: state.relations.length, pendingRelations: 0, reviewTasks: 0 },
          eval: evalInfo,
        },
        lastCompletedStage: 'EVAL',
      };
      const snap = state.snapshots[build.snapshotId];
      if (snap) {
        snap.status = 'VALIDATED';
        snap.docCount = docs.length;
        snap.chunkCount = totalChunks;
        snap.updatedAt = new Date().toISOString();
        snap.metrics = { evalPassed: true, purged: false, eval: { ...evalInfo.metrics, gate: evalInfo.metrics.gate } };
      }
    }
    return;
  }
  const index = Math.min(BUILD_STAGES.length - 1, Math.floor(elapsed / STAGE_DURATION_MS));
  const stage = BUILD_STAGES[index];
  build.task.stage = stage;
  build.task.status = 'RUNNING';
  const completed = BUILD_STAGES.slice(0, index);
  build.task.checkpoint = {
    completed: [...completed],
    docRevisions: build.task.checkpoint?.docRevisions ?? {},
    stageData: build.task.checkpoint?.stageData ?? {},
    lastCompletedStage: completed[completed.length - 1],
  };
}

export { BUILD_STAGES };
