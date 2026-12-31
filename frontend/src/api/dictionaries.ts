/**
 * Centralised Chinese copy and code -> label dictionaries (GAP-10: the backend has no /api/dictionaries endpoint,
 * so the dictionary lives in this local file; error codes mirror the backend ErrorCode enum).
 */

export interface ErrorCopy {
  message: string;
  domain: ErrorDomain;
}

export type ErrorDomain =
  | 'INGEST'
  | 'CHUNK'
  | 'BUILD'
  | 'INDEX'
  | 'GRAPH'
  | 'RETRIEVAL'
  | 'GENERATION'
  | 'EVAL'
  | 'AUTH'
  | 'STORAGE'
  | 'NETWORK'
  | 'UNKNOWN';

export const ERROR_DICTIONARY: Record<string, ErrorCopy> = {
  INGEST_EMPTY_FILE: { message: '文件为空', domain: 'INGEST' },
  INGEST_TOO_LARGE: { message: '文件超过大小或页数限制', domain: 'INGEST' },
  INGEST_UNSUPPORTED_TYPE: { message: '不支持的文件类型', domain: 'INGEST' },
  INGEST_TYPE_MISMATCH: { message: '文件真实内容与声明格式不符', domain: 'INGEST' },
  INGEST_PATH_TRAVERSAL: { message: '文件名或路径不合法', domain: 'INGEST' },
  INGEST_PARSE_FAILED: { message: '文档解析失败，已转人工复核', domain: 'INGEST' },
  INGEST_PARSE_GATE_FAILED: { message: '文档未通过解析校验关卡', domain: 'INGEST' },
  CHUNK_VALIDATION_FAILED: { message: '切分结果未通过校验，已转人工复核', domain: 'CHUNK' },
  BUILD_STATE_INVALID: { message: '当前状态不允许该操作', domain: 'BUILD' },
  BUILD_LOCKED: { message: '该知识空间已有构建进行中', domain: 'BUILD' },
  BUILD_STAGE_FAILED: { message: '构建阶段失败，可从断点重试', domain: 'BUILD' },
  INDEX_MODEL_MISMATCH: { message: '索引 Embedding 版本与当前配置不匹配', domain: 'INDEX' },
  INDEX_UNAVAILABLE: { message: '索引服务暂不可用', domain: 'INDEX' },
  GRAPH_HOPS_EXCEEDED: { message: '跳数超过上限', domain: 'GRAPH' },
  GRAPH_ENTITY_NOT_FOUND: { message: '实体不存在', domain: 'GRAPH' },
  RETRIEVAL_FILTER_INVALID: { message: '过滤条件不合法', domain: 'RETRIEVAL' },
  GENERATION_FORMAT_INVALID: { message: '生成结果格式不合规', domain: 'GENERATION' },
  EVAL_GATE_FAILED: { message: '评测指标未达阈值，快照不可发布', domain: 'EVAL' },
  EVAL_REPORT_INVALID: { message: '评测报告缺少分子或分母', domain: 'EVAL' },
  AUTH_UNAUTHENTICATED: { message: '未识别请求身份', domain: 'AUTH' },
  AUTH_FORBIDDEN: { message: '无权访问该资源', domain: 'AUTH' },
  STORAGE_UNAVAILABLE: { message: '存储服务暂不可用', domain: 'STORAGE' },
  MODEL_UNAVAILABLE: { message: '模型服务暂不可用', domain: 'GENERATION' },
  RESOURCE_NOT_FOUND: { message: '资源不存在', domain: 'UNKNOWN' },
  RESOURCE_CONFLICT: { message: '资源已存在', domain: 'UNKNOWN' },
  VALIDATION_FAILED: { message: '请求参数不合法', domain: 'UNKNOWN' },
  INTERNAL_ERROR: { message: '服务内部错误', domain: 'UNKNOWN' },
  NETWORK_ERROR: { message: '网络连接失败，请检查后端服务是否可用', domain: 'NETWORK' },
  TIMEOUT: { message: '请求超时，请稍后重试', domain: 'NETWORK' },
  STREAM_INTERRUPTED: { message: '流式连接中断，已保留已生成内容', domain: 'GENERATION' },
  UNKNOWN: { message: '未知错误', domain: 'UNKNOWN' },
};

export function errorMessage(code: string | null | undefined, fallback?: string | null): string {
  if (code === 'VALIDATION_FAILED' && fallback) {
    return fallback;
  }
  if (code && ERROR_DICTIONARY[code]) {
    return ERROR_DICTIONARY[code].message;
  }
  return fallback || ERROR_DICTIONARY.UNKNOWN.message;
}

export function errorDomain(code: string | null | undefined): ErrorDomain {
  if (code && ERROR_DICTIONARY[code]) {
    return ERROR_DICTIONARY[code].domain;
  }
  return 'UNKNOWN';
}

/** Text shown next to a copied traceId; every error surface renders this helper. */
export const COPY = {
  traceId: 'traceId',
  copyTraceId: '复制 traceId',
  copied: '已复制',
  retry: '重试',
  loading: '加载中…',
  empty: '暂无数据',
  search: '搜索',
  reset: '重置',
  confirm: '确认',
  cancel: '取消',
  close: '关闭',
  refresh: '刷新',
} as const;

export const BUILD_STAGES = ['PARSE', 'CHUNK', 'EMBED', 'INDEX', 'GRAPH', 'EVAL'] as const;

export const STAGE_LABELS: Record<string, string> = {
  PARSE: '解析',
  CHUNK: '切分',
  EMBED: '向量化',
  INDEX: '索引构建',
  GRAPH: '图谱抽取',
  EVAL: '评测闸门',
  routing: '部署路由',
  rewrite: '查询改写',
  bm25: 'BM25 召回',
  dense: 'Dense 召回',
  graph: '图谱召回',
  fusion: 'RRF 融合',
  rerank: '精排',
  assemble: '上下文组装',
  dual_run: '灰度双跑',
  exact: '精确匹配',
};

export function stageLabel(stage: string): string {
  return STAGE_LABELS[stage] || STAGE_LABELS[stage.toUpperCase()] || stage;
}

export const BUILD_STATUS_LABELS: Record<string, string> = {
  PENDING: '排队中',
  RUNNING: '构建中',
  SUCCEEDED: '构建成功',
  FAILED: '构建失败',
  CANCELLED: '已取消',
};

export const SNAPSHOT_STATUS_LABELS: Record<string, string> = {
  BUILDING: '构建中',
  VALIDATED: '已通过评测闸门',
  REJECTED: '未通过评测闸门',
  FAILED: '构建失败',
  PUBLISHED: '已发布',
  ROLLED_BACK: '已回滚',
};

export const DEPLOYMENT_STATUS_LABELS: Record<string, string> = {
  GRAYING: '灰度中',
  ACTIVE: '生效中',
  PAUSED: '已暂停',
  SUPERSEDED: '已被替换',
  ROLLED_BACK: '已回滚',
};

export const REVISION_STATUS_LABELS: Record<string, string> = {
  DRAFT: '草稿',
  PARSED: '已解析',
  CHUNKED: '已切分',
  BUILT: '已构建',
  FAILED: '失败',
};

export const PARSE_STATUS_LABELS: Record<string, string> = {
  PARSED: '已就绪',
  FAILED: '解析失败',
  PARSE_FAILED: '解析失败',
  DEGRADED: '降级解析',
  PENDING: '解析中',
};

export const INTENT_LABELS: Record<string, string> = {
  KEYWORD: '关键词',
  SEMANTIC: '语义',
  RELATIONAL: '关系',
};

export const CATEGORY_LABELS: Record<string, string> = {
  KEYWORD: '关键词',
  SEMANTIC: '语义',
  RELATIONAL: '关系',
};

export const REVIEW_TYPE_LABELS: Record<string, string> = {
  PARSE_FAIL: '解析失败复核',
  ENTITY_MERGE: '实体合并审核',
  GRAPH_RELATION: '关系审核',
};

export const REVIEW_DECISION_LABELS: Record<string, string> = {
  APPROVED: '已通过',
  REJECTED: '已拒绝',
  APPROVE: '通过',
  REJECT: '拒绝',
};

export const CHANGE_TYPE_LABELS: Record<string, string> = {
  CREATE: '创建',
  UPDATE: '更新',
  DELETE: '删除',
  ACL_UPDATE: '权限变更',
  BUILD: '构建',
  BUILD_CANCEL: '取消构建',
  PUBLISH: '发布',
  ROLLBACK: '回滚',
  REDRIVE: '死信重投',
  DISMISS: '死信忽略',
  IGNORE_DIFF: '忽略差异',
  REVIEW: '复核',
  REPARSE: '重新解析',
  SNAPSHOT_PURGE: '快照清理',
  SNAPSHOT_PURGE_EXPIRED: '过期快照清理',
  SOURCE_CHANGE: '来源变更',
};

export const EVENT_TYPE_LABELS: Record<string, string> = {
  INDEX_BUILD: '索引构建',
  LEXICAL_INDEX_BUILD: '倒排索引构建',
  DOC_DELETE: '文档删除',
  ACL_SYNC: 'ACL 同步',
  ES_ALIAS_SWITCH: '倒排别名切换',
  GRAPH_SYNC: '图谱同步',
  GRAPH_REBUILD: '图谱重建',
  RECONCILE_REPAIR: '对账修复',
  SNAPSHOT_PURGE: '快照清理',
};

export const DEAD_LETTER_CATEGORY_LABELS: Record<string, string> = {
  TIMEOUT: '超时',
  CLIENT_ERROR: '客户端错误',
  SERVER_ERROR: '服务端错误',
  DEPENDENCY_UNAVAILABLE: '依赖不可用',
  OTHER: '其他',
  UNKNOWN: '未知',
};

export const DIFF_TYPE_LABELS: Record<string, string> = {
  MISSING: '缺失',
  EXTRA: '多余',
  CHECKSUM: '摘要不一致',
  VERSION: '版本不一致',
};

export const STORE_TYPE_LABELS: Record<string, string> = {
  VECTOR: '向量索引',
  LEXICAL: '倒排索引',
  GRAPH: '图谱',
};

export const RELATION_TYPE_LABELS: Record<string, string> = {
  PART_OF: 'PART_OF（A 是 B 的一部分）',
  DEPENDS_ON: 'DEPENDS_ON（A 依赖 B）',
  CAUSES: 'CAUSES（A 导致 B）',
  DEFINED_AS: 'DEFINED_AS（A 被定义为 B）',
  BELONGS_TO: 'BELONGS_TO（A 属于 B）',
};

export const RELATION_SHORT_LABELS: Record<string, string> = {
  PART_OF: '属于部分',
  DEPENDS_ON: '依赖',
  CAUSES: '导致',
  DEFINED_AS: '定义为',
  BELONGS_TO: '属于',
};

export const STRATEGY_LABELS: Record<string, string> = {
  FIXED_WINDOW: '固定窗口',
  SEMANTIC: '语义切分',
  STRUCTURAL_CLAUSE: '结构条款',
  PARENT_CHILD: '父子块',
  RECURSIVE_SECTION: '递归章节',
  ROW_RECORD: '行记录',
};

// ---------- 能力项（F-AUTH-04、F-APP-03） ----------

export type Capability =
  | 'kb:read'
  | 'doc:read'
  | 'doc:write'
  | 'build:read'
  | 'build:write'
  | 'deploy:read'
  | 'deploy:write'
  | 'eval:read'
  | 'eval:write'
  | 'graph:read'
  | 'graph:write'
  | 'ops:read'
  | 'ops:write'
  | 'audit:read';

/**
 * The backend authorises every request from the session token and returns the capability list from
 * GET /api/auth/me / POST /api/auth/login; the local role mapping mirrors com.example.kb.security.Capabilities
 * for UX-only gating (hide/disable controls). The backend stays the source of truth and every 403 is surfaced.
 */
export const ROLE_CAPABILITIES: Record<string, Capability[]> = {
  admin: [
    'kb:read',
    'doc:read',
    'doc:write',
    'build:read',
    'build:write',
    'deploy:read',
    'deploy:write',
    'eval:read',
    'eval:write',
    'graph:read',
    'graph:write',
    'ops:read',
    'ops:write',
    'audit:read',
  ],
  editor: [
    'kb:read',
    'doc:read',
    'doc:write',
    'build:read',
    'build:write',
    'deploy:read',
    'deploy:write',
    'eval:read',
    'eval:write',
    'graph:read',
    'graph:write',
  ],
  ops: ['kb:read', 'doc:read', 'build:read', 'deploy:read', 'eval:read', 'graph:read', 'ops:read', 'ops:write', 'audit:read'],
  viewer: ['kb:read', 'doc:read', 'build:read', 'deploy:read', 'eval:read', 'graph:read'],
};

export const DEFAULT_CAPABILITIES: Capability[] = ['kb:read', 'eval:read', 'graph:read'];

export function capabilitiesForRoles(roles: string[]): Capability[] {
  const set = new Set<Capability>();
  for (const role of roles) {
    for (const cap of ROLE_CAPABILITIES[role.toLowerCase()] || []) {
      set.add(cap);
    }
  }
  if (set.size === 0) {
    DEFAULT_CAPABILITIES.forEach((c) => set.add(c));
  }
  return Array.from(set);
}

/**
 * Maps the backend capability names (GET /api/auth/me, /api/auth/login, /api/capabilities: kb:read, kb:write,
 * kb:admin, document:write, build:write, deploy:write, eval:read/write, graph:read/write, ops:read/write,
 * audit:read) onto the frontend capability union used for UI gating. Falls back to the local role mapping when
 * the backend returns no capability list.
 */
export function capabilitiesFromBackend(backendCaps: string[] | undefined | null, roles: string[]): Capability[] {
  if (!backendCaps || backendCaps.length === 0) return capabilitiesForRoles(roles);
  const raw = new Set(backendCaps.map((c) => c.toLowerCase()));
  const out = new Set<Capability>();
  const canReadKb = raw.has('kb:read') || raw.has('kb:write') || raw.has('kb:admin');
  if (canReadKb) {
    out.add('kb:read');
    out.add('doc:read');
    out.add('build:read');
    out.add('deploy:read');
  }
  if (raw.has('document:write') || raw.has('kb:write') || raw.has('kb:admin')) out.add('doc:write');
  if (raw.has('build:write') || raw.has('kb:admin')) out.add('build:write');
  if (raw.has('deploy:write') || raw.has('kb:admin')) out.add('deploy:write');
  if (raw.has('eval:read') || raw.has('eval:write')) out.add('eval:read');
  if (raw.has('eval:write')) out.add('eval:write');
  if (raw.has('graph:read') || raw.has('graph:write')) out.add('graph:read');
  if (raw.has('graph:write')) out.add('graph:write');
  if (raw.has('ops:read') || raw.has('ops:write') || raw.has('audit:read')) out.add('ops:read');
  if (raw.has('ops:write')) out.add('ops:write');
  if (raw.has('audit:read')) out.add('audit:read');
  if (out.size === 0) return capabilitiesForRoles(roles);
  return Array.from(out);
}

export const CAPABILITY_LABELS: Record<Capability, string> = {
  'kb:read': '知识空间查看',
  'doc:read': '文档查看',
  'doc:write': '文档管理',
  'build:read': '构建查看',
  'build:write': '构建操作',
  'deploy:read': '发布查看',
  'deploy:write': '发布操作',
  'eval:read': '评测查看',
  'eval:write': '评测操作',
  'graph:read': '图谱查看',
  'graph:write': '图谱操作',
  'ops:read': '运营查看',
  'ops:write': '运营操作',
  'audit:read': '审计查看',
};

// ---------- 演示身份（对应 V2__seed_users.sql） ----------

export const DEMO_USERS = [
  { userId: 'alice', displayName: 'Alice Admin', roles: ['admin', 'editor'] },
  { userId: 'bob', displayName: 'Bob Editor', roles: ['editor'] },
  { userId: 'carol', displayName: 'Carol Viewer', roles: ['viewer'] },
] as const;
