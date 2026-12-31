/**
 * In-memory mock backend used by the MSW handlers (VITE_ENABLE_MOCK=true) and the contract tests.
 * The shapes mirror the Spring Boot API exactly: envelope { code, message, data, traceId }, 0-based pagination,
 * bearer session token identity and the backend SSE event names (meta / delta / citation / done / error).
 */
import type {
  AuditLog,
  BuildTask,
  Chunk,
  Citation,
  ConversationDetail,
  DeadLetter,
  Deployment,
  DocumentRecord,
  DocumentRevision,
  EntityRecord,
  EvalQuestion,
  EvalReport,
  EvalRun,
  FailedSample,
  GraphQualityAnnotation,
  Kb,
  PatrolRecord,
  ReconcileDiff,
  ReconcileRun,
  ReviewTask,
  TraceReplay,
} from '@/api/types';

export const MOCK_IDS = {
  kb: 'kbdemo0000000000000000000000001',
  doc: 'docdemo000000000000000000000001',
  policyDoc: 'docdemo000000000000000000000002',
  snapshot: 'snapdemo00000000000000000000001',
  deployment: 'depdemo000000000000000000000001',
  buildTask: 'builddemo0000000000000000000001',
  entityOrder: 'ent0000000000000000000000000001',
  entityGateway: 'ent0000000000000000000000000002',
};

export interface MockBuild {
  task: BuildTask;
  startedAt: number;
  snapshotId: string;
}

export interface MockEvalRun {
  run: EvalRun;
  startedAt: number;
  durationMs: number;
  report: EvalReport;
}

export interface MockRelation {
  relationId: string;
  kbId: string;
  sourceId: string;
  targetId: string;
  type: string;
  sourceChunkId: string | null;
  confidence: number;
  reviewStatus: string;
  channel: string;
}

export interface MockConversation {
  id: string;
  kbId: string;
  actorId: string;
  title?: string | null;
  messages: ConversationDetail['messages'];
  createdAt: string;
  updatedAt: string;
  summary: ConversationDetail['summary'];
}

export interface MockState {
  kbs: Kb[];
  deletedKbs?: Array<Kb & { deleted?: boolean }>;
  documents: DocumentRecord[];
  revisions: Record<string, DocumentRevision[]>;
  chunks: Record<string, Chunk[]>;
  builds: Map<string, MockBuild>;
  snapshots: Record<
    string,
    {
      id: string;
      kbId: string;
      status: string;
      taskId: string;
      createdAt: string;
      updatedAt?: string;
      docCount?: number | null;
      chunkCount?: number | null;
      metrics?: Record<string, unknown> | null;
      purged?: boolean;
    }
  >;
  deployments: Deployment[];
  evalQuestions: EvalQuestion[];
  evalRuns: Map<string, MockEvalRun>;
  failedSamples: FailedSample[];
  reviewTasks: ReviewTask[];
  deadLetters: DeadLetter[];
  patrols: PatrolRecord[];
  reconcileRuns: ReconcileRun[];
  reconcileDiffs: ReconcileDiff[];
  auditLogs: AuditLog[];
  entities: EntityRecord[];
  relations: MockRelation[];
  graphAnnotations: Record<string, GraphQualityAnnotation>;
  conversations: Record<string, MockConversation>;
  traces: Record<string, TraceReplay>;
  seq: number;
}

const nowIso = () => new Date().toISOString();

export function nextId(prefix: string): string {
  state.seq += 1;
  return `${prefix}${String(state.seq).padStart(8, '0')}${Math.random().toString(16).slice(2, 10)}`;
}

function chunkContent(docId: string, revisionId: string, kbId: string, ordinal: number, content: string, sectionPath: string, pageNo: number): Chunk {
  return {
    id: `${docId.slice(0, 10)}chunk${String(ordinal).padStart(4, '0')}`,
    revisionId,
    documentId: docId,
    kbId,
    ordinal,
    content,
    tokenCount: Math.max(4, Math.round(content.length / 1.6)),
    embeddingModel: 'local-hash-embed',
    embeddingVersion: '1',
    strategyName: 'STRUCTURAL_CLAUSE',
    strategyVersion: 'STRUCTURAL_CLAUSE@v1-mock0001',
    sectionPath,
    pageNo,
    parentChunkId: null,
    acl: [{ principalType: 'USER', principalId: 'alice', permission: 'ADMIN' }],
    sourceUri: `mock://${docId}`,
    docVersion: 1,
    createdAt: nowIso(),
  };
}

/** Splits uploaded text into clause-ish chunks for the mock corpus. */
export function buildChunks(docId: string, revisionId: string, kbId: string, text: string): Chunk[] {
  const lines = text
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter(Boolean);
  const chunks: Chunk[] = [];
  let section = '正文';
  let ordinal = 0;
  for (const line of lines) {
    if (/^#{1,6}\s+/.test(line)) {
      section = line.replace(/^#{1,6}\s+/, '');
      continue;
    }
    if (line.startsWith('<!--')) continue;
    for (let i = 0; i < line.length; i += 180) {
      const piece = line.slice(i, i + 180);
      chunks.push(chunkContent(docId, revisionId, kbId, ordinal++, piece, section, 1));
    }
  }
  return chunks;
}

function seedRevision(docId: string, version: number, text: string, _kbId: string, createdAt: string): DocumentRevision {
  const revId = `rev${docId.slice(3, 12)}v${version}`;
  return {
    id: revId,
    documentId: docId,
    version,
    status: 'BUILT',
    createdBy: 'alice',
    createdAt,
    updatedAt: createdAt,
    parseStatus: 'PARSED',
    parseError: null,
    pageCount: 1,
    parsed: { title: docId, type: 'MARKDOWN', blocks: [{ sectionPath: '正文', pageNo: 1, content: text }], tables: [], pageCount: 1, meta: {} },
    parseMeta: { pageCount: 1, totalChars: text.length, avgCharsPerPage: text.length, blankPages: 0, blankPageRatio: 0, replacementCharRatio: 0, degradeActions: [], missingPages: [] },
  };
}

const POLICY_TEXT = `# 差旅与报销制度
## 住宿标准
一线城市出差住宿费每晚不超过600元，二线城市每晚不超过450元，其他城市每晚不超过350元。
## 年假规定
员工入职满一年后享有带薪年假，年假需提前3个工作日在OA系统提交申请。
## 例外条款
例外：因突发疾病或直系亲属重大疾病需要紧急处理的，可先休假后补办手续。`;

const GRAPH_TEXT = `# 服务依赖关系
订单服务依赖支付网关。
支付网关是订单服务的一部分。
网络抖动导致支付超时。`;

function seed(): MockState {
  const createdAt = '2026-12-01T08:00:00Z';
  const kb: Kb = {
    id: MOCK_IDS.kb,
    name: '制度与手册知识库',
    ownerId: 'alice',
    acl: [
      { principalType: 'USER', principalId: 'alice', permission: 'ADMIN' },
      { principalType: 'ROLE', principalId: 'editor', permission: 'READ' },
    ],
    defaultStrategy: 'STRUCTURAL_CLAUSE',
    chunkConfig: null,
    description: '用于演示与端到端测试的制度/手册知识库',
    createdAt,
    updatedAt: createdAt,
  };
  const policyRev = seedRevision(MOCK_IDS.doc, 1, POLICY_TEXT, kb.id, createdAt);
  const graphRev = seedRevision(MOCK_IDS.policyDoc, 1, GRAPH_TEXT, kb.id, createdAt);
  const policyChunks = buildChunks(MOCK_IDS.doc, policyRev.id, kb.id, POLICY_TEXT);
  const graphChunks = buildChunks(MOCK_IDS.policyDoc, graphRev.id, kb.id, GRAPH_TEXT);
  const documents: DocumentRecord[] = [
    {
      id: MOCK_IDS.doc,
      kbId: kb.id,
      title: '差旅与报销制度',
      sourceUri: 'mock://policy.md',
      sourceName: 'policy.md',
      fileType: 'MARKDOWN',
      tags: ['制度', '报销'],
      acl: kb.acl,
      activeRevisionId: policyRev.id,
      deletedAt: null,
      createdBy: 'alice',
      createdAt,
      updatedAt: createdAt,
      indexedAt: createdAt,
      indexRevisionId: policyRev.id,
      indexSnapshotId: MOCK_IDS.snapshot,
      metadata: {},
    },
    {
      id: MOCK_IDS.policyDoc,
      kbId: kb.id,
      title: '服务依赖关系',
      sourceUri: 'mock://graph.md',
      sourceName: 'graph.md',
      fileType: 'MARKDOWN',
      tags: ['图谱'],
      acl: kb.acl,
      activeRevisionId: graphRev.id,
      deletedAt: null,
      createdBy: 'alice',
      createdAt,
      updatedAt: createdAt,
      indexedAt: createdAt,
      indexRevisionId: graphRev.id,
      indexSnapshotId: MOCK_IDS.snapshot,
      metadata: {},
    },
  ];
  const deployment: Deployment = {
    id: MOCK_IDS.deployment,
    kbId: kb.id,
    snapshotId: MOCK_IDS.snapshot,
    version: 1,
    status: 'ACTIVE',
    grayRatio: 0,
    dualRun: false,
    operator: 'alice',
    grayMetrics: null,
    pausedAt: null,
    activatedAt: createdAt,
    rolledBackAt: null,
    createdAt,
  };
  const entities: EntityRecord[] = [
    { id: MOCK_IDS.entityOrder, kbId: kb.id, canonicalName: '订单服务', normalizedName: '订单服务', aliases: ['OrderService'], type: 'SERVICE', mergedIntoId: null, createdAt, updatedAt: createdAt },
    { id: MOCK_IDS.entityGateway, kbId: kb.id, canonicalName: '支付网关', normalizedName: '支付网关', aliases: ['PayGateway'], type: 'SERVICE', mergedIntoId: null, createdAt, updatedAt: createdAt },
  ];
  const relations: MockRelation[] = [
    { relationId: 'rel0000000000000000000000000001', kbId: kb.id, sourceId: MOCK_IDS.entityOrder, targetId: MOCK_IDS.entityGateway, type: 'DEPENDS_ON', sourceChunkId: graphChunks[0]?.id ?? null, confidence: 0.92, reviewStatus: 'APPROVED', channel: 'rule' },
    { relationId: 'rel0000000000000000000000000002', kbId: kb.id, sourceId: MOCK_IDS.entityGateway, targetId: MOCK_IDS.entityOrder, type: 'PART_OF', sourceChunkId: graphChunks[1]?.id ?? null, confidence: 0.88, reviewStatus: 'APPROVED', channel: 'rule' },
  ];
  const evalQuestions: EvalQuestion[] = [
    { id: 'q001', version: 'v1', query: '一线城市出差住宿费每晚限额是多少？', expectedChunkIds: [policyChunks[0]?.id ?? ''], expectedDocIds: [MOCK_IDS.doc], expectedSnippet: '一线城市出差住宿费每晚不超过600元', category: 'SEMANTIC', note: '', kbId: kb.id },
    { id: 'q002', version: 'v1', query: '年假需要提前几个工作日申请？', expectedChunkIds: [], expectedDocIds: [MOCK_IDS.doc], expectedSnippet: '年假需提前3个工作日在OA系统提交申请', category: 'KEYWORD', note: '', kbId: kb.id },
    { id: 'q003', version: 'v1', query: '订单服务依赖哪个服务？', expectedChunkIds: [], expectedDocIds: [MOCK_IDS.policyDoc], expectedSnippet: '订单服务依赖支付网关', category: 'RELATIONAL', note: '', kbId: kb.id },
  ];
  return {
    kbs: [kb],
    deletedKbs: [],
    documents,
    revisions: { [MOCK_IDS.doc]: [policyRev], [MOCK_IDS.policyDoc]: [graphRev] },
    chunks: { [MOCK_IDS.doc]: policyChunks, [MOCK_IDS.policyDoc]: graphChunks },
    builds: new Map(),
    snapshots: {
      [MOCK_IDS.snapshot]: {
        id: MOCK_IDS.snapshot,
        kbId: kb.id,
        status: 'PUBLISHED',
        taskId: MOCK_IDS.buildTask,
        createdAt,
        updatedAt: createdAt,
        docCount: 2,
        chunkCount: policyChunks.length + graphChunks.length,
        metrics: { evalPassed: true, purged: false },
      },
    },
    deployments: [deployment],
    evalQuestions,
    evalRuns: new Map(),
    failedSamples: [],
    reviewTasks: [
      {
        id: 'review00000000000000000000000001',
        type: 'ENTITY_MERGE',
        targetType: 'ENTITY',
        targetId: MOCK_IDS.entityGateway,
        payload: { sourceEntityId: MOCK_IDS.entityGateway, targetEntityId: MOCK_IDS.entityOrder, sourceName: '支付网关', targetName: '订单服务', reason: 'similar_name' },
        status: 'PENDING',
        decision: null,
        operator: null,
        comment: null,
        createdAt,
        resolvedAt: null,
      },
    ],
    deadLetters: [
      {
        id: 'dl00000000000000000000000000001',
        event_id: 'evt0000000000000000000000000001',
        reason: 'ConnectException: lexical index unavailable',
        created_at: createdAt,
        resolved_at: null,
        resolution: null,
        event_type: 'LEXICAL_INDEX_BUILD',
        aggregate_id: MOCK_IDS.snapshot,
        retry_count: 3,
      },
    ],
    patrols: [],
    reconcileRuns: [
      { id: 'rec0000000000000000000000000001', kb_id: kb.id, status: 'CLOSED', started_at: createdAt, finished_at: createdAt, diff_count: 1 },
    ],
    reconcileDiffs: [
      {
        id: 'diff000000000000000000000000001',
        run_id: 'rec0000000000000000000000000001',
        document_id: MOCK_IDS.doc,
        revision_id: policyRev.id,
        store_type: 'VECTOR',
        diff_type: 'MISSING',
        status: 'OPEN',
        repaired_at: null,
        detail: 'count mismatch expected 3 actual 2',
      },
    ],
    auditLogs: [
      { id: 'audit000000000000000000000000001', doc_id: MOCK_IDS.doc, change_type: 'CREATE', timestamp: createdAt, operator: 'alice', result: 'SUCCESS', error_message: null, trace_id: 'seedtrace000000000000000000000001', detail: '{"type":"DOCUMENT"}' },
    ],
    entities,
    relations,
    graphAnnotations: {},
    conversations: {},
    traces: {},
    seq: 100,
  };
}

export const state: MockState = seed();

export function resetMockState(): void {
  const fresh = seed();
  Object.assign(state, fresh);
}

export function makeRate(numerator: number, denominator: number): { value: number; numerator: number; denominator: number } {
  return { value: denominator === 0 ? 0 : numerator / denominator, numerator, denominator };
}

/** Deterministic evaluation report fixture with explicit numerators, denominators and false positives. */
export function buildEvalReport(runId: string, kbId: string, snapshotId: string, baselineRunId: string | null): EvalReport {
  const current = {
    questionCount: 3,
    evalSetVersion: 'v1',
    retrieval: {
      k: 10,
      recallAtK: makeRate(2.75, 3),
      hitRateAtK: makeRate(3, 3),
      mrr: makeRate(2.5, 3),
      ndcgAtK: makeRate(2.6, 3),
      totalQuestions: 3,
      rankingPoorCases: 1,
      recallDeficientCases: 0,
    },
    generation: {
      faithfulness: makeRate(3, 3),
      answerAccuracy: makeRate(2, 3),
      citationAccuracy: makeRate(2, 3),
      humanReviewSample: ['q001', 'q002'],
      humanReviewSampleSize: 2,
      humanReviewSampleRatio: 0.667,
    },
    index: { annRecall: makeRate(2.9, 3) },
    endToEnd: {
      latencyMs: { p50: 12, p95: 30, p99: 45, avg: 16, count: 3 },
      tokens: { promptTokens: 1200, completionTokens: 180, totalTokens: 1380, count: 3 },
      cost: { total: 0.012, currency: 'CNY', calls: 3, byModel: {} },
    },
    performance: {
      searchLatencyMs: { p50: 8, p95: 18, p99: 25, avg: 10, count: 3, targetP99Ms: 1500, passed: true },
      streamFirstTokenMs: { p95: 15, targetP95Ms: 2000, passed: true },
      answerLatencyMs: { p99: 45, targetP99Ms: 8000, passed: true },
      importThroughput: { pages: 12, buildSeconds: 2.5, pagesPerHour: 17280, targetPagesPerHour: 5000, passed: true },
      conditions: { runtime: 'mock', models: { generation: 'local-extractive@1' } },
    },
    gate: { passed: true, reasons: [], thresholds: { minRecallAtK: 0.8, minFaithfulness: 0.75, minCitationAccuracy: 0.85 } },
  };
  const baseline = baselineRunId
    ? {
        ...current,
        retrieval: { ...current.retrieval, recallAtK: makeRate(2.4, 3), hitRateAtK: makeRate(3, 3), mrr: makeRate(2.2, 3), ndcgAtK: makeRate(2.3, 3) },
        generation: { ...current.generation, answerAccuracy: makeRate(2, 3) },
      }
    : null;
  const comparison = baseline
    ? {
        baselineRunId: baselineRunId as string,
        totalQuestions: 3,
        comparableQuestions: 3,
        matrix: { beforeRightAfterRight: 2, beforeRightAfterWrong: 0, beforeWrongAfterRight: 1, beforeWrongAfterWrong: 0 },
        regressions: [],
        fixes: ['q002'],
        falsePositive: makeRate(1, 2),
        percentages: {
          regressionRate: makeRate(0, 3),
          fixRate: makeRate(1, 3),
          passRateBefore: makeRate(2, 3),
          passRateAfter: makeRate(3, 3),
        },
      }
    : null;
  const report: EvalReport = {
    runId,
    kbId,
    snapshotId,
    evalSetVersion: 'v1',
    gitCommit: 'mock-commit',
    status: 'SUCCEEDED',
    createdAt: nowIso(),
    finishedAt: nowIso(),
    parameters: { finalTopK: 5, fusionK: 60, rerankTopN: 50, bm25TopK: 50, denseTopK: 50, graphTopK: 20, evalK: 10, minRecallAtK: 0.8, minFaithfulness: 0.75, minCitationAccuracy: 0.85 },
    current,
    validation: { valid: true, errors: [] },
    hasBaseline: Boolean(baseline),
    baselineRunId: baselineRunId ?? null,
    baseline,
    comparison,
    baselineNote: baseline ? undefined : '无基线',
  };
  report.markdown = `# 评测报告\n\n- runId: \`${runId}\`\n- 评测集版本: \`v1\`\n\n## 当前指标\n\n| 指标 | 分子 | 分母 | 数值 |\n|---|---|---|---|\n| Recall@K | 2.7500 | 3.0000 | 0.9167 |\n| 引用准确率 | 2.0000 | 3.0000 | 0.6667 |\n\n## 回归对比\n\n- 误报条数: 1.0/2.0 = 0.5000\n\n## 性能实测\n\n| 指标 | 实测 | 目标 | 结论 |\n|---|---|---|---|\n| POST /api/search P99 | 25.0000 ms | ≤ 1500 ms | 达标 |\n\n### 测试条件\n\n- runtime: mock\n`;
  return report;
}

export function findChunk(chunkId: string): { chunk: Chunk; doc: DocumentRecord } | null {
  for (const doc of state.documents) {
    for (const c of state.chunks[doc.id] ?? []) {
      if (c.id === chunkId) return { chunk: c, doc };
    }
  }
  return null;
}

export function toCitation(chunk: Chunk, doc: DocumentRecord, index: number): Citation {
  return {
    index,
    chunkId: chunk.id,
    docId: doc.id,
    title: doc.title,
    pageNo: chunk.pageNo,
    sectionPath: chunk.sectionPath,
    quote: chunk.content.slice(0, 80),
  };
}
