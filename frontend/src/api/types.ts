/**
 * Backend contract types (aligned with the Spring Boot API in ../src/main/java/com/example/kb/api).
 * Where the frontend spec and the backend differ, the backend shape is authoritative; every divergence is
 * documented in docs/ADAPTATIONS.md (frontend root) and normalised inside the endpoint layer.
 */

export interface ApiEnvelope<T> {
  code: string;
  message: string;
  data: T;
  traceId: string;
}

export interface PageResult<T> {
  items: T[];
  page: number;
  size: number;
  total: number;
}

export interface PageParams {
  page?: number;
  size?: number;
}

// ---------- 身份与 ACL ----------

export type PrincipalType = 'USER' | 'ROLE';
export type Permission = 'READ' | 'WRITE' | 'ADMIN';

export interface AclEntry {
  principalType: PrincipalType;
  principalId: string;
  permission: Permission;
}

export interface SessionUser {
  userId: string;
  roles: string[];
  displayName?: string;
}

// ---------- 知识库 ----------

export interface Kb {
  id: string;
  name: string;
  ownerId: string;
  acl: AclEntry[];
  defaultStrategy: string | null;
  chunkConfig: Record<string, unknown> | null;
  description?: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface CreateKbPayload {
  name: string;
  description?: string;
  defaultStrategy?: string;
  chunkConfig?: Record<string, unknown>;
}

export interface DeletedKb extends Kb {
  deleted: boolean;
}

// ---------- 文档 ----------

export interface DocumentRecord {
  id: string;
  kbId: string;
  title: string;
  sourceUri: string | null;
  sourceName: string | null;
  fileType: string | null;
  tags: string[];
  acl: AclEntry[];
  activeRevisionId: string | null;
  deletedAt: string | null;
  createdBy: string | null;
  createdAt: string;
  updatedAt: string;
  indexedAt: string | null;
  indexRevisionId: string | null;
  indexSnapshotId: string | null;
  metadata: Record<string, unknown> | null;
}

export interface ParsedBlock {
  sectionPath: string | null;
  pageNo: number | null;
  content: string;
}

export interface ParsedTable {
  sheetName: string;
  columns: string[];
  rows: Record<string, unknown>[];
  unit: string | null;
}

export interface ParsedDocument {
  title: string | null;
  type: string | null;
  blocks: ParsedBlock[];
  tables: ParsedTable[];
  pageCount: number;
  meta: Record<string, unknown> | null;
}

export type RevisionStatus = 'DRAFT' | 'PARSED' | 'CHUNKED' | 'BUILT' | 'FAILED';

export interface DocumentRevision {
  id: string;
  documentId: string;
  version: number;
  status: RevisionStatus | string;
  createdBy: string | null;
  createdAt: string;
  updatedAt: string;
  parseStatus: string | null;
  parseError: string | null;
  pageCount: number | null;
  parsed: ParsedDocument | null;
  parseMeta: Record<string, unknown> | null;
}

export interface DocumentDetail {
  document: DocumentRecord;
  activeRevision: DocumentRevision | null;
  latestRevision: DocumentRevision | null;
}

export interface UploadResult {
  documentId: string;
  revisionId: string;
  version: number;
  parseStatus: string;
  failureReason: string | null;
  errorCode: string | null;
  pageCount: number | null;
  ocrMeta: {
    engine?: string;
    available?: boolean;
    confusionRate?: number;
    expectedChars?: number;
    correctChars?: number;
    groundTruthProvided?: boolean;
    notes?: string[];
  } | null;
  degradeActions: string[];
  missingPages: number[];
  reviewTaskId: string | null;
  title: string | null;
}

export interface UpdateDocumentPayload {
  title?: string;
  tags?: string[];
  acl?: AclEntry[];
  metadata?: Record<string, unknown>;
}

// ---------- 分块 ----------

export interface Chunk {
  id: string;
  revisionId: string;
  documentId: string;
  kbId: string;
  ordinal: number;
  content: string;
  tokenCount: number;
  embeddingModel: string | null;
  embeddingVersion: string | null;
  strategyName: string | null;
  strategyVersion: string | null;
  sectionPath: string | null;
  pageNo: number | null;
  parentChunkId: string | null;
  acl: AclEntry[];
  sourceUri: string | null;
  docVersion: number | null;
  createdAt: string;
}

// ---------- 构建与快照 ----------

export type BuildStage = 'PARSE' | 'CHUNK' | 'EMBED' | 'INDEX' | 'GRAPH' | 'EVAL';
export type BuildStatus = 'PENDING' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED';

export interface BuildCheckpoint {
  completed?: BuildStage[];
  docRevisions?: Record<string, string>;
  stageData?: Record<string, Record<string, unknown>>;
  lastCompletedStage?: BuildStage | string;
  lastFailedStage?: BuildStage | string;
  [key: string]: unknown;
}

export interface BuildTask {
  id: string;
  kbId: string;
  snapshotId: string | null;
  mode: string;
  status: BuildStatus;
  stage: BuildStage | string;
  checkpoint: BuildCheckpoint | null;
  errorCode: string | null;
  errorMessage: string | null;
  createdBy: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface StartBuildResponse {
  buildTaskId: string;
  snapshotId: string | null;
  status: BuildStatus;
}

export type SnapshotStatus =
  | 'BUILDING'
  | 'VALIDATED'
  | 'REJECTED'
  | 'FAILED'
  | 'PUBLISHED'
  | 'ROLLED_BACK';

// ---------- 发布 ----------

export type DeploymentStatus = 'GRAYING' | 'ACTIVE' | 'PAUSED' | 'SUPERSEDED' | 'ROLLED_BACK';

export type GrayMetrics = Record<string, unknown>;

export interface Deployment {
  id: string;
  kbId: string;
  snapshotId: string;
  version: number;
  status: DeploymentStatus;
  grayRatio: number;
  dualRun: boolean;
  operator: string | null;
  grayMetrics: GrayMetrics | null;
  pausedAt: string | null;
  activatedAt: string | null;
  rolledBackAt: string | null;
  createdAt: string;
}

export interface PublishPayload {
  kbId: string;
  snapshotId: string;
  grayRatio?: number;
  dualRun?: boolean;
}

export interface DualRunCoverage {
  [key: string]: unknown;
}

// ---------- 检索与生成 ----------

export type Intent = 'KEYWORD' | 'SEMANTIC' | 'RELATIONAL';

export interface Candidate {
  chunkId: string;
  documentId: string;
  revisionId: string | null;
  kbId: string;
  content: string;
  sectionPath: string | null;
  pageNo: number | null;
  parentChunkId: string | null;
  strategyVersion: string | null;
  embeddingVersion: string | null;
  ordinal: number;
  path: string;
  pathScore: number;
  pathRank: number;
  fusedScore: number;
  rerankScore: number | null;
  finalRank: number | null;
  exactMatch: boolean;
  title: string | null;
}

export interface AssembledItem {
  citationNo: number;
  chunkId: string;
  docId: string;
  title: string | null;
  pageNo: number | null;
  sectionPath: string | null;
  content: string;
  quote: string | null;
  score: number;
  exactMatch: boolean;
  truncated: boolean;
  parentChunkId: string | null;
  matchedChunkId: string | null;
}

export interface RankChange {
  chunkId: string;
  before: number;
  after: number;
  fusedScore: number;
  rerankScore: number;
  exactMatch: boolean;
  pinned: boolean;
}

export interface StageEntry {
  stage: string;
  candidates?: number;
  shortlisted?: number;
  durationMs?: number;
  degraded?: boolean;
  error?: string;
  inputCandidates?: number;
  fusedCandidates?: number;
  exactMatch?: boolean;
  inputCount?: number;
  outputCount?: number;
  rankChanges?: RankChange[];
  rewritten?: boolean;
  hyde?: boolean | null;
  retrievalQuery?: string;
  detail?: string;
  [key: string]: unknown;
}

export interface SearchOutcome {
  traceId: string;
  kbId: string;
  query: string;
  intent: Intent;
  exactMatch: boolean;
  degraded: boolean;
  failedPaths: string[];
  candidates: Candidate[];
  assembled: AssembledItem[];
  dropped: Array<Record<string, unknown>>;
  stages: StageEntry[];
  routing: Record<string, unknown> | null;
  totalTokens: number;
  retrievalQuery: string | null;
  modelNames: string[];
  retrievalLatencyMs: number;
  cached: boolean;
}

export interface SearchRequest {
  kbId?: string;
  query: string;
  filters?: Record<string, unknown>;
  topK?: number;
}

export interface Citation {
  index: number;
  chunkId: string;
  docId: string;
  title: string | null;
  pageNo: number | null;
  sectionPath: string | null;
  quote: string | null;
}

export interface QueryRequest {
  kbId: string;
  query: string;
  sessionId?: string;
  topK?: number;
  filters?: Record<string, unknown>;
}

export interface QueryResponse {
  answer: string;
  citations: Citation[];
  insufficientEvidence: boolean;
  traceId: string;
  sessionId: string;
  intent: Intent;
  exactMatch: boolean;
  degraded: boolean;
  failedPaths: string[];
  latencyMs: number;
  firstTokenMs: number | null;
  promptTokens: number;
  completionTokens: number;
  cost: number;
  model: string;
  stages: StageEntry[];
  cached: boolean;
  topScore: number | null;
  insufficientReason?: string | null;
}

export interface TraceReplay {
  traceId: string;
  kbId: string;
  actorId: string;
  query: string;
  intent: Intent;
  stages: {
    stages?: StageEntry[];
    context?: {
      items?: AssembledItem[];
      dropped?: Array<Record<string, unknown>>;
      totalTokens?: number;
    };
    routing?: Record<string, unknown>;
    failedPaths?: string[];
    retrievalQuery?: string;
  } | null;
  prompt: { system?: string; user?: string } | null;
  answer: Record<string, unknown> | null;
  citedChunkIds: string[];
  modelNames: string[];
  promptTokens: number | null;
  completionTokens: number | null;
  cost: number | null;
  latencyMs: number | null;
  firstTokenMs: number | null;
  degraded: boolean;
  exactMatch: boolean;
  createdAt: string;
}

export interface ConversationMessage {
  id: string;
  role: 'user' | 'assistant' | string;
  content: string;
  citations: Citation[];
  tokenCount: number | null;
  createdAt: string;
}

export interface ConversationSummary {
  text?: string;
  citations?: string[];
  insufficientFlags?: boolean[];
  compressedMessages?: number;
}

export interface ConversationDetail {
  id: string;
  kbId: string;
  actorId: string | null;
  title?: string | null;
  summary: ConversationSummary | null;
  messages: ConversationMessage[];
  createdAt: string;
  updatedAt: string;
}

export interface FeedbackPayload {
  traceId: string;
  rating: string;
  comment?: string;
}

// ---------- 评测 ----------

export type EvalCategory = 'KEYWORD' | 'SEMANTIC' | 'RELATIONAL';

export interface EvalQuestion {
  id: string;
  version: string;
  query: string;
  expectedChunkIds: string[];
  expectedDocIds: string[];
  expectedSnippet: string | null;
  category: EvalCategory | string;
  note: string | null;
  /** null/undefined marks a read-only global corpus question (not shown for a KB). */
  kbId?: string | null;
}

export interface EvalRate {
  /** Null when the denominator is 0 (backend returns { value: null, numerator: 0, denominator: 0 }). */
  value: number | null;
  numerator: number;
  denominator: number;
}

export interface GateInfo {
  passed: boolean;
  /** false when the gate was skipped (no/insufficient applicable questions). */
  verified?: boolean;
  skipped?: boolean;
  skipReason?: string;
  applicableQuestions?: number;
  questionSetSize?: number;
  minApplicableQuestions?: number;
  reasons: string[];
  thresholds: {
    minRecallAtK: number;
    minFaithfulness: number;
    minCitationAccuracy: number;
  };
}

export interface EvalMetrics {
  questionCount?: number;
  evalSetVersion?: string;
  retrieval?: {
    k: number;
    mrr: EvalRate;
    ndcgAtK: EvalRate;
    recallAtK: EvalRate;
    hitRateAtK: EvalRate;
    totalQuestions: number;
    rankingPoorCases: number;
    recallDeficientCases: number;
  };
  generation?: {
    faithfulness: EvalRate;
    answerAccuracy: EvalRate;
    citationAccuracy: EvalRate;
    humanReviewSample?: string[];
    humanReviewSampleSize?: number;
    humanReviewSampleRatio?: number;
  };
  index?: { annRecall?: EvalRate };
  endToEnd?: {
    latencyMs: { p50: number; p95: number; p99: number; avg: number; count: number };
    tokens: { promptTokens: number; completionTokens: number; totalTokens: number; count: number };
    cost: {
      total: number;
      currency: string;
      calls: number;
      byModel: Record<string, Record<string, unknown>>;
    };
  };
  performance?: {
    searchLatencyMs?: { p50: number; p95: number; p99: number; avg: number; count: number; targetP99Ms: number; passed: boolean };
    streamFirstTokenMs?: { p95: number; targetP95Ms: number; passed: boolean };
    answerLatencyMs?: { p99: number; targetP99Ms: number; passed: boolean };
    importThroughput?: { pages: number; buildSeconds: number; pagesPerHour: number; targetPagesPerHour: number; passed: boolean; note?: string };
    conditions?: Record<string, unknown>;
  };
  gate?: GateInfo;
  [key: string]: unknown;
}

export interface EvalRun {
  id: string;
  kbId: string;
  snapshotId: string;
  version: string;
  evalSetVersion: string;
  gitCommit: string | null;
  baselineRunId: string | null;
  status: string;
  metrics: EvalMetrics | null;
  createdAt: string;
  finishedAt: string | null;
}

export interface EvalComparison {
  baselineRunId: string;
  totalQuestions: number;
  comparableQuestions: number;
  matrix: {
    beforeRightAfterRight: number;
    beforeRightAfterWrong: number;
    beforeWrongAfterRight: number;
    beforeWrongAfterWrong: number;
  };
  regressions: string[];
  fixes: string[];
  falsePositive: EvalRate;
  percentages: Record<string, EvalRate>;
  humanReview?: {
    reviewedCases: number;
    answerReviewedCases?: number;
    citationReviewedCases?: number;
    answerAccuracy: EvalRate;
    citationAccuracy: EvalRate;
  };
}

export interface EvalReport {
  runId: string;
  kbId: string;
  snapshotId: string;
  evalSetVersion: string;
  gitCommit: string | null;
  status: string;
  createdAt: string;
  finishedAt: string | null;
  parameters: Record<string, unknown>;
  current: EvalMetrics;
  validation: { valid: boolean; errors: string[] };
  hasBaseline: boolean;
  baselineRunId: string | null;
  baseline: EvalMetrics | null;
  baselineNote?: string;
  comparison: EvalComparison | null;
  regressionGate?: EvalRegressionGate | null;
  markdown?: string;
}

export interface FailedSample {
  id: string;
  trace_id: string;
  kb_id: string;
  query: string;
  answer: string | null;
  citations: unknown[];
  reason: string | null;
  created_at: string;
  promoted_question_id: string | null;
}

export interface NewEvalQuestion {
  query: string;
  category: EvalCategory;
  expectedDocIds: string[];
  expectedSnippet?: string;
  expectedChunkIds?: string[];
  note?: string;
  version?: string;
  kbId?: string;
}

export interface ChunkSuggestion {
  chunkId: string;
  documentId: string;
  docTitle: string;
  ordinal: number;
  content: string;
  sectionPath: string | null;
  pageNo: number | null;
  parentChunkId: string | null;
  score: number;
  exactMatch: boolean;
  source: 'retrieval' | 'browse' | string;
}

export interface EvalOutlineSection {
  sectionPath: string;
  chunkCount: number;
  chunkIds: string[];
  pageNo: number | null;
  ordinalStart: number;
  sampleContent: string;
}

export interface EvalOutlineDoc {
  docId: string;
  title: string;
  sourceName: string | null;
  revisionId: string;
  chunkCount: number;
  sectionCount: number;
  sections: EvalOutlineSection[];
}

export interface EvalOutline {
  snapshotId: string | null;
  docs: EvalOutlineDoc[];
}

export interface EvalPreviewOtherDoc {
  documentId: string;
  title: string;
  sourceName?: string | null;
  matchedChunkCount: number;
  sections: string[];
}

export interface EvalPreviewResolvedChunk {
  chunkId: string;
  documentId: string;
  docTitle: string;
  ordinal: number;
  content: string;
  sectionPath: string | null;
  pageNo: number | null;
  matchedSnippet: boolean;
}

export interface EvalQuestionPreview {
  valid: boolean;
  errors: string[];
  warnings: string[];
  resolvedCount: number;
  resolvedChunkIds: string[];
  resolvedChunks: EvalPreviewResolvedChunk[];
  snippetHitCount: number;
  otherDocs: EvalPreviewOtherDoc[];
  duplicateQuestionIds: string[];
}

export interface EvalQuestionPreviewBatchItem extends EvalQuestionPreview {
  index: number;
  query: string | null;
}

export interface EvalQuestionPreviewBatch {
  items: EvalQuestionPreviewBatchItem[];
  validCount: number;
  errorCount: number;
  warningCount: number;
  snapshotId?: string | null;
}

export interface EvalDraft {
  query: string;
  category: EvalCategory | string;
  expectedDocIds: string[];
  expectedChunkIds: string[];
  expectedSnippet: string | null;
  note: string | null;
  docId: string;
  docTitle: string;
  sectionPath: string | null;
  sourceChunkIds: string[];
  heuristic?: boolean;
  valid: boolean;
  warnings: string[];
  errors: string[];
  otherDocs: EvalPreviewOtherDoc[];
  resolvedCount: number;
}

export interface EvalGenerateResult {
  items: EvalDraft[];
  snapshotId?: string | null;
  model?: string;
  fallback?: boolean;
}

// ---------- 运维 / 审核 / 审计 ----------

export interface ReviewTask {
  id: string;
  type: 'PARSE_FAIL' | 'ENTITY_MERGE' | 'GRAPH_RELATION' | string;
  targetType: string | null;
  targetId: string | null;
  payload: Record<string, unknown> | null;
  status: 'PENDING' | 'RESOLVED' | string;
  decision: string | null;
  operator: string | null;
  comment: string | null;
  createdAt: string;
  resolvedAt: string | null;
}

export interface DeadLetter {
  id: string;
  event_id: string;
  reason: string | null;
  created_at: string;
  resolved_at: string | null;
  resolution: string | null;
  event_type: string | null;
  aggregate_id: string | null;
  retry_count: number | null;
}

export interface PatrolRecord {
  id: string;
  run_at: string;
  unresolved_count: number;
  redriven_count: number;
  note: string | null;
}

export interface ReconcileDiff {
  id: string;
  run_id: string;
  document_id: string | null;
  revision_id: string | null;
  store_type: 'VECTOR' | 'LEXICAL' | 'GRAPH' | string;
  diff_type: 'MISSING' | 'EXTRA' | 'CHECKSUM' | 'VERSION' | string;
  status: string;
  repaired_at: string | null;
  detail: string | null;
}

export interface ReconcileRun {
  id: string;
  kb_id: string | null;
  status: string;
  started_at: string;
  finished_at: string | null;
  diff_count: number;
}

export interface AuditLog {
  id: string;
  doc_id: string | null;
  change_type: string;
  timestamp: string;
  operator: string | null;
  result: string | null;
  error_message: string | null;
  trace_id: string | null;
  detail: string | null;
}

export interface AuditQuery {
  docId?: string;
  changeType?: string;
  operator?: string;
  from?: string;
  to?: string;
  traceId?: string;
  page?: number;
  size?: number;
}

export interface IndexHealth {
  generatedAt: string;
  counts: { missing: number; stale: number; versionMismatch: number };
  healthy: boolean;
  missing: Array<Record<string, unknown>>;
  stale: Array<Record<string, unknown>>;
  versionMismatch: Array<Record<string, unknown>>;
  graph?: Array<{ kbId: string; entities: number; relations: number; neo4jAvailable: boolean }>;
}

// ---------- 图谱 ----------

export interface EntityRecord {
  id: string;
  kbId: string;
  canonicalName: string;
  normalizedName: string | null;
  aliases: string[];
  type: string | null;
  mergedIntoId: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface EntityView {
  id: string;
  canonicalName: string;
  type: string | null;
  aliases: string[];
  depth?: number;
}

export interface RelationView {
  relationId: string;
  type: string;
  sourceId: string;
  targetId: string;
  sourceChunkId: string | null;
  confidence: number;
  reviewStatus: string | null;
  channel: string | null;
  direction: 'OUTGOING' | 'INCOMING' | string;
  neighbor?: EntityView;
}

export interface NeighborsResponse {
  entity: EntityView;
  neighbors: RelationView[];
}

export interface ExpandResponse {
  root: string;
  hops: number;
  maxHops: number;
  nodes: EntityView[];
  edges: RelationView[];
}

export interface GraphPathResponse {
  found: boolean;
  nodes: EntityView[];
  edges: RelationView[];
}

export interface GraphQuality {
  [key: string]: unknown;
}

// ---------- 结构化查询 ----------

export interface StructuredMetricSpec {
  fn: 'SUM' | 'AVG' | 'COUNT' | 'MAX' | 'MIN' | 'YOY';
  column: string;
  alias?: string;
}

export interface StructuredFilterSpec {
  column: string;
  op: 'EQ' | 'NE' | 'GT' | 'GTE' | 'LT' | 'LTE' | 'CONTAINS';
  value: string | number;
}

export interface StructuredQueryRequest {
  kbId: string;
  tableId?: string;
  metrics: StructuredMetricSpec[];
  dimensions?: string[];
  filters?: StructuredFilterSpec[];
  limit?: number;
}

export interface StructuredQueryResponse {
  kbId: string;
  tableId: string;
  documentId?: string;
  sheetName?: string;
  unit?: string | null;
  columns?: string[];
  rows: Array<Record<string, unknown>>;
  limited?: boolean;
  [key: string]: unknown;
}

// ---------- 功能补全新增 ----------

export interface KbMember {
  principalType: PrincipalType;
  principalId: string;
  permission: Permission;
  owner: boolean;
}

export interface AddMemberPayload {
  principalType: PrincipalType;
  principalId: string;
  permission: Permission;
}

export interface SnapshotRecord {
  id: string;
  kbId: string;
  buildTaskId: string | null;
  status: string;
  chunkCount: number | null;
  docCount: number | null;
  createdAt: string;
  updatedAt: string;
  metrics: Record<string, unknown> | null;
  active: boolean;
  graying: boolean;
  purged: boolean;
  evalGate: Record<string, unknown> | null;
}

export interface SnapshotEvalResult {
  snapshotId: string;
  kbId: string;
  status: string;
  eval: Record<string, unknown> | null;
  latestRun: Record<string, unknown> | null;
}

export interface SnapshotPurgeResult {
  snapshotId: string;
  kbId?: string;
  purged: boolean;
  alreadyPurged?: boolean;
  delivered?: boolean;
  eventId?: string;
}

export interface EvalRegressionGate {
  baselineRunId: string;
  comparableQuestions: number;
  regressions: string[];
  regressionRate: EvalRate | null;
  threshold: number;
  passed: boolean;
  reasons: string[];
}

export interface MetricsSummary {
  generatedAt: string;
  kbId: string | null;
  qa: {
    queriesLast5m: number;
    retrievalHitRate: EvalRate | null;
    avgLatencyMs: number | null;
    citationAccuracy: number | null;
    citationAccuracyNumerator?: number | null;
    citationAccuracyDenominator?: number | null;
    humanReviewedCases: number;
    negativeFeedbackRate: EvalRate | null;
  };
  index: {
    dlqSize: number;
    pendingOutbox: number;
    staleDocsCount: number;
    indexSuccessRate: number | null;
    partialIndexCount: number;
    aclMismatchCount: number;
  };
}

export type TimeseriesMetric = 'queries' | 'latencyMs' | 'hitRate' | 'feedback' | 'negativeFeedback';

export interface MetricTimeseriesPoint {
  time: string | null;
  count: number | null;
  value: number | null;
}

export interface MetricTimeseries {
  metric: TimeseriesMetric | string;
  kbId: string | null;
  minutes: number;
  bucketSeconds: number;
  points: MetricTimeseriesPoint[];
}

export interface DeadLetterStats {
  total: number;
  unresolved: number;
  byEventType: Record<string, number>;
  byReasonCategory: Record<string, number>;
}

export interface DeadLetterBatchItem {
  deadLetterId: string;
  status: string;
  delivered?: boolean;
  error?: string;
}

export interface DeadLetterBatchResult {
  total: number;
  delivered: number;
  results: DeadLetterBatchItem[];
}

export interface DeadLetterDismissResult {
  deadLetterId: string;
  eventId?: string;
  status: string;
  resolution?: string;
}

export interface DeadLetterDismissBatchResult {
  total: number;
  dismissed: number;
  results: DeadLetterBatchItem[];
}

export interface IgnoreDiffResult {
  diffId: string;
  ignored: boolean;
  alreadyIgnored?: boolean;
  status?: string;
  storeType?: string;
  snapshotId?: string;
}

export interface IgnoreDiffBatchResult {
  total: number;
  ignored: number;
  results: Array<{ diffId: string; status: string; error?: string }>;
}

export interface RepairDiffResult {
  diffId: string;
  repaired: boolean;
  alreadyRepaired?: boolean;
  storeType?: string;
  kbId?: string;
  snapshotId?: string;
  delivered?: boolean;
  eventId?: string;
}

export interface RebuildIndexResult {
  buildTaskId?: string;
  snapshotId?: string;
  kbId?: string;
  store?: string;
  rebuilt?: boolean;
  eventId?: string;
}

export interface GraphRelationSummary {
  id: string;
  kbId: string;
  sourceId: string;
  targetId: string;
  sourceName: string | null;
  targetName: string | null;
  type: string;
  direction: string;
  sourceChunkId: string | null;
  confidence: number;
  reviewStatus: string | null;
  extractionChannel: string | null;
  snapshotId: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface GraphRelationDetail extends GraphRelationSummary {
  sourceEntity?: EntityView;
  targetEntity?: EntityView;
  sourceChunk?: {
    id: string;
    documentId: string;
    sectionPath: string | null;
    pageNo: number | null;
    content: string;
  };
}

export interface GraphQualityRate {
  numerator: number;
  denominator: number;
  rate: number | null;
}

export interface GraphQualityResult {
  sampleSize: number;
  entitySampleSize: number;
  relationSampleSize: number;
  source: 'human' | 'auto' | string;
  humanAnnotated: boolean;
  entityAnnotatedCount: number;
  relationAnnotatedCount: number;
  entityAccuracy: GraphQualityRate;
  relationAccuracy: GraphQualityRate;
  directionErrorRate: GraphQualityRate;
  entityCoverage?: GraphQualityRate;
  relationCoverage?: GraphQualityRate;
  directionErrorRelationIds: string[];
}

export interface GraphQualityAnnotation {
  id?: string;
  kbId?: string;
  targetType: 'ENTITY' | 'RELATION' | string;
  targetId: string;
  verdict: 'CORRECT' | 'INCORRECT' | string;
  directionCorrect?: boolean | null;
  direction_correct?: boolean | null;
  operator?: string | null;
  note?: string | null;
  createdAt?: string;
  updatedAt?: string;
}

export interface GraphQualityEntitySample {
  targetType: 'ENTITY';
  targetId: string;
  canonicalName: string;
  type: string | null;
  aliases: string[];
  annotation: GraphQualityAnnotation | null;
}

export interface GraphQualityRelationSample {
  targetType: 'RELATION';
  targetId: string;
  sourceId: string;
  targetEntityId: string;
  sourceName: string | null;
  targetName: string | null;
  relationType: string;
  confidence: number;
  sourceChunkId: string | null;
  annotation: GraphQualityAnnotation | null;
}

export interface GraphQualitySamples {
  kbId: string;
  sampleSize: number;
  entitySampleSize: number;
  relationSampleSize: number;
  entities: GraphQualityEntitySample[];
  relations: GraphQualityRelationSample[];
}

export interface GraphQualityAnnotateResult {
  saved: number;
  errors: string[];
}

export interface ChunkDetail {
  chunk: Chunk;
  document: { id: string; title: string; sourceName: string; kbId: string } | null;
}

export interface ChunkStats {
  chunkId: string;
  documentId: string;
  kbId: string;
  citedCount: number;
  lastCitedAt: string | null;
}

export interface ReparseResult {
  revisionId: string;
  parseStatus: string;
  failureReason: string | null;
  errorCode: string | null;
  pageCount: number;
  ocrMeta: Record<string, unknown> | null;
  degradeActions: string[];
  missingPages: number[];
  reviewTaskId: string | null;
}

export interface SourceSyncResult {
  documentId: string;
  checked: boolean;
  source?: string;
  reason?: string;
  changed?: boolean;
  remoteUpdatedAt?: string | null;
  previousUpdatedAt?: string | null;
  contentFetched?: boolean;
  revisionId?: string;
  version?: number;
  parseStatus?: string;
  buildTaskId?: string | null;
  buildError?: string | null;
  recorded?: boolean;
}

export interface ConversationListItem {
  id: string;
  kbId: string;
  actorId: string | null;
  title: string | null;
  summary: ConversationSummary | null;
  messageCount: number;
  createdAt: string;
  updatedAt: string;
}

export interface ReviewResolvePayload {
  decision: 'APPROVE' | 'REJECT';
  comment?: string;
  relationType?: string;
  reverseDirection?: boolean;
  confidence?: number;
}

export interface AuthIdentity {
  userId: string;
  roles: string[];
  capabilities?: string[];
  token?: string;
  expiresAt?: string;
}

// ---------- 审计整改新增 ----------

export interface DocumentSummary extends DocumentRecord {
  parseStatus: string;
  parseError?: string | null;
  pageCount?: number | null;
  chunkCount: number;
  revisionVersion?: number | null;
}

export interface DocumentListParams extends PageParams {
  q?: string;
  tag?: string;
  status?: string;
  sort?: string;
  order?: 'asc' | 'desc';
}

export interface RawTextResult {
  documentId: string;
  revisionId: string | null;
  version?: number | null;
  source: string;
  text: string;
  pageCount?: number | null;
}

export interface StructuredTable {
  id: string;
  documentId: string;
  revisionId: string;
  sheetName: string | null;
  columns: string[];
  rowCount: number;
  unit: string | null;
}

export interface GlobalSearchDocumentHit {
  kbId: string;
  kbName: string;
  docId: string;
  title: string;
  fileType: string | null;
  sourceName: string | null;
}

export interface GlobalSearchChunkHit {
  kbId: string;
  kbName: string;
  docId: string;
  docTitle: string;
  chunkId: string;
  ordinal: number;
  sectionPath: string | null;
  snippet: string;
}

export interface GlobalSearchResult {
  query: string;
  documents: GlobalSearchDocumentHit[];
  chunks: GlobalSearchChunkHit[];
}

export interface GraphOverviewNode extends EntityView {
  degree?: number;
}

export interface GraphOverviewEdge {
  id: string;
  relationId: string;
  sourceId: string;
  targetId: string;
  type: string;
  direction?: string;
  confidence: number;
  reviewStatus?: string | null;
  sourceChunkId?: string | null;
}

export interface GraphOverview {
  kbId: string;
  totalEntities: number;
  totalRelations: number;
  truncated: boolean;
  nodes: GraphOverviewNode[];
  edges: GraphOverviewEdge[];
}

export interface GraphMergeRecord {
  id: string;
  kb_id: string;
  source_entity_id: string;
  target_entity_id: string;
  operator: string | null;
  status: string;
  source_aliases?: string | null;
  created_at: string;
  rolled_back_at: string | null;
  sourceName?: string;
  targetName?: string;
}

export interface GrayThresholds {
  windowSeconds: number;
  minHitRate: number;
  maxAvgLatencyMs: number;
  minCitationAccuracy: number;
  maxNegativeFeedbackRate: number;
}
