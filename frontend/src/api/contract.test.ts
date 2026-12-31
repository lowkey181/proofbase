import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import { server } from '@/mocks/server';
import { MOCK_IDS, resetMockState, state } from '@/mocks/db';
import { ApiError } from './client';
import { streamQuery, type StreamEvent } from './streams';
import { kbApi } from './endpoints/kb';
import { documentsApi } from './endpoints/documents';
import { buildsApi } from './endpoints/builds';
import { deploymentsApi } from './endpoints/deployments';
import { searchApi } from './endpoints/search';
import { queryApi } from './endpoints/query';
import { evalApi } from './endpoints/eval';
import { opsApi } from './endpoints/ops';
import { graphApi } from './endpoints/graph';
import { metricsApi } from './endpoints/metrics';
import { reviewApi } from './endpoints/review';
import { snapshotsApi } from './endpoints/snapshots';
import { chunksApi } from './endpoints/chunks';
import { metadataApi } from './endpoints/metadata';
import { authApi } from './endpoints/auth';
import { globalApi } from './endpoints/global';
import { structuredApi } from './endpoints/structured';
import { useSessionStore } from '@/stores/session';

const POLICY_MD = '# 差旅制度\n## 住宿标准\n一线城市出差住宿费每晚不超过600元，二线城市每晚不超过450元。\n## 年假\n年假需提前3个工作日在OA系统提交申请。\n';

beforeAll(() => server.listen({ onUnhandledRequest: 'error' }));
afterEach(() => server.resetHandlers());
beforeEach(() => {
  resetMockState();
  useSessionStore.getState().login({ userId: 'alice', roles: ['admin', 'editor'] }, { token: 'mock-token-alice' });
});
afterAll(() => server.close());

describe('contract: knowledge bases', () => {
  it('returns the paginated envelope shape { items, page, size, total } with 0-based paging', async () => {
    const page = await kbApi.list({ page: 0, size: 10 });
    expect(page).toMatchObject({ page: 0, size: 10 });
    expect(Array.isArray(page.items)).toBe(true);
    expect(page.total).toBeGreaterThanOrEqual(1);
    expect(page.items[0]).toHaveProperty('ownerId');
    expect(page.items[0]).toHaveProperty('acl');
  });

  it('rejects duplicate names per owner with RESOURCE_CONFLICT', async () => {
    await expect(kbApi.create({ name: '制度与手册知识库' })).rejects.toMatchObject({ code: 'RESOURCE_CONFLICT', status: 409 });
    const created = await kbApi.create({ name: '新的知识空间', defaultStrategy: 'FIXED_WINDOW' });
    expect(created.id).toBeTruthy();
    const withAcl = await kbApi.setAcl(created.id, [{ principalType: 'USER', principalId: 'bob', permission: 'READ' }]);
    expect(withAcl.acl.some((e) => e.principalId === 'bob' && e.permission === 'READ')).toBe(true);
    expect(withAcl.acl.some((e) => e.principalId === 'alice' && e.permission === 'ADMIN')).toBe(true);
  });
});

describe('contract: documents, builds, publish and retrieval', () => {
  it('rejects a ZIP masquerading as PDF with 415 INGEST_TYPE_MISMATCH', async () => {
    const fakePdf = new File([new Uint8Array([0x50, 0x4b, 0x03, 0x04, 0x14, 0x00])], 'fake.pdf', { type: 'application/pdf' });
    await expect(documentsApi.upload(MOCK_IDS.kb, fakePdf)).rejects.toMatchObject({ code: 'INGEST_TYPE_MISMATCH', status: 415 });
  });

  it('uploads a document, builds it, publishes the snapshot and returns search hits', async () => {
    const file = new File([POLICY_MD], 'policy.md', { type: 'text/markdown' });
    const uploaded = await documentsApi.upload(MOCK_IDS.kb, file, { tags: ['制度'] });
    expect(uploaded).toMatchObject({ parseStatus: 'PARSED', version: 1 });
    expect(uploaded.documentId).toBeTruthy();

    const detail = await documentsApi.get(uploaded.documentId);
    expect(detail.document.title).toBe('policy');
    expect(detail.document.tags).toEqual(['制度']);
    expect(detail.latestRevision?.parseStatus).toBe('PARSED');
    const chunks = await documentsApi.chunks(uploaded.documentId);
    expect(chunks.length).toBeGreaterThan(0);
    expect(chunks[0]).toHaveProperty('strategyVersion');

    const started = await buildsApi.start(MOCK_IDS.kb, 'INCREMENTAL');
    expect(started.snapshotId).toBeTruthy();
    const build = state.builds.get(started.buildTaskId)!;
    build.startedAt = Date.now() - 10_000;
    const task = await buildsApi.get(started.buildTaskId);
    expect(task.status).toBe('SUCCEEDED');
    expect(task.checkpoint?.completed).toEqual(['PARSE', 'CHUNK', 'EMBED', 'INDEX', 'GRAPH', 'EVAL']);

    const deployment = await deploymentsApi.publish({ kbId: MOCK_IDS.kb, snapshotId: started.snapshotId as string });
    expect(deployment.status).toBe('ACTIVE');

    const outcome = await searchApi.search({ kbId: MOCK_IDS.kb, query: '一线城市出差住宿费每晚限额是多少？', topK: 5 });
    expect(outcome).toHaveProperty('traceId');
    expect(outcome.candidates.length).toBeGreaterThan(0);
    expect(outcome.candidates[0].content).toContain('600元');
    expect(outcome.assembled[0].citationNo).toBe(1);
    expect(outcome.stages.map((s) => s.stage)).toEqual(expect.arrayContaining(['routing', 'rewrite', 'bm25', 'dense', 'graph', 'fusion', 'rerank', 'assemble']));

    const trace = await searchApi.trace(outcome.traceId);
    expect(trace.traceId).toBe(outcome.traceId);
    expect(trace.stages?.stages?.length).toBeGreaterThan(0);
  });

  it('streams meta/delta/citation/done events and persists the conversation', async () => {
    const events: StreamEvent[] = [];
    await streamQuery({ kbId: MOCK_IDS.kb, query: '一线城市出差住宿费每晚限额是多少？' }, { onEvent: (e) => events.push(e) });
    const types = events.map((e) => e.type);
    expect(types[0]).toBe('meta');
    expect(types).toContain('delta');
    expect(types).toContain('citation');
    expect(types[types.length - 1]).toBe('done');
    const meta = events.find((e) => e.type === 'meta');
    expect(meta).toMatchObject({ intent: 'SEMANTIC' });
    const done = events.find((e) => e.type === 'done');
    expect(done).toMatchObject({ insufficientEvidence: false });
    if (done && done.type === 'done') {
      expect(done.answer).toContain('600元');
      const sessionId = meta && meta.type === 'meta' && meta.sessionId ? meta.sessionId : '';
      const conv = await queryApi.conversation(sessionId);
      expect(conv.messages.length).toBeGreaterThanOrEqual(2);
      const deleted = await queryApi.deleteLastTurn(sessionId);
      expect(deleted.deletedCount).toBe(2);
      const after = await queryApi.conversation(sessionId);
      expect(after.messages.length).toBe(0);
    }
  });

  it('returns the insufficient-evidence fallback for out-of-corpus questions', async () => {
    const events: StreamEvent[] = [];
    await streamQuery({ kbId: MOCK_IDS.kb, query: '公司食堂今天午餐供应什么菜？' }, { onEvent: (e) => events.push(e) });
    const done = events.find((e) => e.type === 'done');
    expect(done).toMatchObject({ insufficientEvidence: true });
    expect(events.some((e) => e.type === 'citation')).toBe(false);
  });
});

describe('contract: evaluation', () => {
  it('runs an evaluation and returns a report with numerators, denominators and false positives', async () => {
    const started = await evalApi.startRun({ kbId: MOCK_IDS.kb, snapshotId: MOCK_IDS.snapshot, evalSetVersion: 'v1' });
    expect(started.status).toBe('RUNNING');
    const entry = state.evalRuns.get(started.runId)!;
    entry.startedAt = Date.now() - 5_000;
    const run = await evalApi.getRun(started.runId);
    expect(run.status).toBe('SUCCEEDED');
    expect(run.metrics?.retrieval?.recallAtK.denominator).toBe(3);

    const report = await evalApi.getReport(started.runId);
    expect(report.validation.valid).toBe(true);
    expect(report.hasBaseline).toBe(true);
    expect(report.comparison?.matrix.beforeRightAfterRight).toBe(2);
    expect(report.comparison?.falsePositive).toMatchObject({ numerator: 1, denominator: 2 });
    expect(report.comparison?.percentages.regressionRate.denominator).toBe(3);
    expect(report.markdown).toContain('评测报告');

    const questions = await evalApi.listQuestions({ version: 'v1', page: 0, size: 2 });
    expect(questions).toMatchObject({ page: 0, size: 2 });
    expect(questions.items[0]).toHaveProperty('expectedDocIds');

    const added = await evalApi.addQuestions({ version: 'v1', questions: [{ query: '新题目', category: 'SEMANTIC', expectedDocIds: [MOCK_IDS.doc], expectedSnippet: '片段' }] });
    expect(added).toHaveLength(1);

    const reviewed = await evalApi.review(started.runId, 'q001', { answerCorrect: false, citationCorrect: true, comment: '人工复核' });
    expect(reviewed.updated).toBe(1);
    expect(reviewed.answerCorrect).toBe(false);
    const refreshed = await evalApi.getReport(started.runId);
    expect(refreshed.comparison?.humanReview?.reviewedCases).toBe(1);
    expect(refreshed.comparison?.humanReview?.answerAccuracy.denominator).toBe(1);
  });

  it('supports question authoring: outline, chunk suggestions, anchor preview, batch validation and draft generation', async () => {
    const outline = await evalApi.outline(MOCK_IDS.kb);
    expect(outline.snapshotId).toBeTruthy();
    expect(outline.docs.length).toBeGreaterThanOrEqual(1);
    expect(outline.docs[0].sections.length).toBeGreaterThan(0);

    const browse = await evalApi.suggestChunks({ kbId: MOCK_IDS.kb, docId: MOCK_IDS.doc, keyword: '600元', topK: 5 });
    expect(browse.length).toBeGreaterThan(0);
    expect(browse[0].content).toContain('600元');

    const suggested = await evalApi.suggestChunks({ kbId: MOCK_IDS.kb, query: '一线城市出差住宿费每晚限额是多少？', topK: 5 });
    expect(suggested.length).toBeGreaterThan(0);
    expect(suggested[0]).toHaveProperty('docTitle');

    const preview = await evalApi.previewQuestion(MOCK_IDS.kb, {
      query: '一线城市出差住宿费每晚限额是多少？',
      category: 'SEMANTIC',
      expectedDocIds: [MOCK_IDS.doc],
      expectedSnippet: '一线城市出差住宿费每晚不超过600元',
    });
    expect(preview.valid).toBe(true);
    expect(preview.resolvedCount).toBeGreaterThan(0);

    const invalid = await evalApi.previewQuestion(MOCK_IDS.kb, {
      query: '不存在的题目',
      category: 'SEMANTIC',
      expectedDocIds: [MOCK_IDS.doc],
      expectedSnippet: '根本不存在的片段',
    });
    expect(invalid.valid).toBe(false);
    expect(invalid.errors.length).toBeGreaterThan(0);

    const batch = await evalApi.previewQuestions(MOCK_IDS.kb, 'v1', [
      { query: '一线城市出差住宿费每晚限额是多少？', category: 'SEMANTIC', expectedDocIds: [MOCK_IDS.doc], expectedSnippet: '一线城市出差住宿费每晚不超过600元' },
      { query: '一线城市出差住宿费每晚限额是多少？', category: 'SEMANTIC', expectedDocIds: [MOCK_IDS.doc], expectedSnippet: '一线城市出差住宿费每晚不超过600元' },
    ]);
    expect(batch.validCount).toBe(2);
    expect(batch.items[1].warnings.some((w) => w.includes('重复问题'))).toBe(true);

    const section = outline.docs[0].sections[0];
    const generated = await evalApi.generateDrafts({
      kbId: MOCK_IDS.kb,
      sections: [{ docId: outline.docs[0].docId, sectionPath: section.sectionPath }],
      countPerSection: 1,
    });
    expect(generated.items.length).toBeGreaterThan(0);
    expect(generated.items[0]).toHaveProperty('expectedSnippet');
  });
});

describe('contract: ops, graph, review and metrics', () => {
  it('serves dead letters, audit logs, review tasks and index health shapes', async () => {
    const dlq = await opsApi.listDeadLetters({ page: 0, size: 10 });
    expect(dlq).toMatchObject({ page: 0, size: 10 });
    const audit = await opsApi.auditLogs({ page: 0, size: 10 });
    expect(audit.items[0]).toHaveProperty('change_type');
    expect(audit.items[0]).toHaveProperty('trace_id');
    const tasks = await reviewApi.listTasks({ status: 'PENDING' }, { page: 0, size: 10 });
    expect(tasks.items[0].type).toBe('ENTITY_MERGE');
    const resolved = await reviewApi.resolveTask(tasks.items[0].id, 'APPROVE', 'ok');
    expect(resolved.status).toBe('RESOLVED');
    expect(resolved.decision).toBe('APPROVED');
    const health = await opsApi.indexHealth();
    expect(health).toHaveProperty('healthy');
    expect(health.counts).toHaveProperty('missing');
  });

  it('serves graph entities, neighbors, expand and enforces the hop limit', async () => {
    const entities = await graphApi.entities(MOCK_IDS.kb);
    expect(entities.length).toBeGreaterThanOrEqual(2);
    const neighbors = await graphApi.neighbors(MOCK_IDS.kb, MOCK_IDS.entityOrder);
    expect(neighbors.entity.canonicalName).toBe('订单服务');
    expect(neighbors.neighbors.length).toBeGreaterThan(0);
    const expanded = await graphApi.expand(MOCK_IDS.kb, MOCK_IDS.entityOrder, 1);
    expect(expanded.maxHops).toBe(3);
    expect(expanded.nodes.length).toBeGreaterThanOrEqual(2);
    await expect(graphApi.expand(MOCK_IDS.kb, MOCK_IDS.entityOrder, 4)).rejects.toMatchObject({ code: 'GRAPH_HOPS_EXCEEDED' });
  });

  it('parses Prometheus text into the 9 index + 4 QA metric cards', async () => {
    const snapshot = await metricsApi.snapshot();
    expect(snapshot.cards.filter((c) => c.group === 'index')).toHaveLength(9);
    expect(snapshot.cards.filter((c) => c.group === 'qa' && c.key !== 'first_token_seconds')).toHaveLength(4);
    expect(snapshot.cards.find((c) => c.key === 'index_lag_seconds')?.value).toBe(12);
    expect(snapshot.cards.find((c) => c.key === 'retrieval_hit_rate_at_k')?.value).toBe(0.92);
    expect(snapshot.alertRules.length).toBeGreaterThan(0);
  });

  it('converts unknown resources into ApiError with RESOURCE_NOT_FOUND', async () => {
    await expect(kbApi.get('missing-id')).rejects.toBeInstanceOf(ApiError);
    await expect(kbApi.get('missing-id')).rejects.toMatchObject({ code: 'RESOURCE_NOT_FOUND', status: 404 });
  });
});

describe('contract: feature-completion endpoints', () => {
  it('logs in with username/password, issues an opaque token and serves capabilities and dictionaries', async () => {
    const identity = await authApi.login('alice', 'demo-password');
    expect(identity.userId).toBe('alice');
    expect(identity.token).toBe('mock-token-alice');
    expect(identity.capabilities).toContain('ops:write');
    useSessionStore.getState().login({ userId: identity.userId, roles: identity.roles }, { token: identity.token });
    const me = await authApi.me();
    expect(me.roles).toContain('admin');
    const loggedOut = await authApi.logout();
    expect(loggedOut.loggedOut).toBe(true);
    const caps = await metadataApi.capabilities();
    expect(caps.capabilities).toContain('kb:read');
    const dict = await metadataApi.dictionaries();
    expect(dict.strategies).toContain('STRUCTURAL_CLAUSE');
  });

  it('manages kb members through the dedicated member endpoints', async () => {
    const before = await kbApi.members(MOCK_IDS.kb);
    expect(before.some((m) => m.owner && m.principalId === 'alice')).toBe(true);
    const added = await kbApi.addMember(MOCK_IDS.kb, { principalType: 'USER', principalId: 'bob', permission: 'WRITE' });
    expect(added.some((m) => m.principalId === 'bob' && m.permission === 'WRITE')).toBe(true);
    const removed = await kbApi.removeMember(MOCK_IDS.kb, 'USER', 'bob');
    expect(removed.some((m) => m.principalId === 'bob')).toBe(false);
  });

  it('lists builds, cancels a running build, lists snapshots, reads eval and purges', async () => {
    const started = await buildsApi.start(MOCK_IDS.kb, 'INCREMENTAL');
    const list = await buildsApi.list({ kbId: MOCK_IDS.kb, page: 0, size: 10 });
    expect(list.items.some((t) => t.id === started.buildTaskId)).toBe(true);
    const cancelled = await buildsApi.cancel(started.buildTaskId);
    expect(cancelled.status).toBe('CANCELLED');

    const second = await buildsApi.start(MOCK_IDS.kb, 'FULL');
    const build = state.builds.get(second.buildTaskId)!;
    build.startedAt = Date.now() - 10_000;
    const finished = await buildsApi.get(second.buildTaskId);
    expect(finished.status).toBe('SUCCEEDED');
    const snaps = await snapshotsApi.list(MOCK_IDS.kb, { page: 0, size: 10 });
    const snap = snaps.items.find((s) => s.id === second.snapshotId);
    expect(snap).toBeTruthy();
    expect(snap?.evalGate).toBeTruthy();
    const evalResult = await snapshotsApi.evalResult(second.snapshotId as string);
    expect(evalResult.snapshotId).toBe(second.snapshotId);
    const purged = await snapshotsApi.purge(second.snapshotId as string);
    expect(purged.purged).toBe(true);
    await expect(snapshotsApi.purge(MOCK_IDS.snapshot)).rejects.toMatchObject({ code: 'BUILD_STATE_INVALID' });
  });

  it('lists eval runs and updates/deletes eval questions', async () => {
    const started = await evalApi.startRun({ kbId: MOCK_IDS.kb, snapshotId: MOCK_IDS.snapshot, evalSetVersion: 'v1' });
    const runs = await evalApi.listRuns({ kbId: MOCK_IDS.kb, page: 0, size: 10 });
    expect(runs.items.some((r) => r.id === started.runId)).toBe(true);
    const added = await evalApi.addQuestions({ version: 'v1', questions: [{ query: '待编辑题目', category: 'SEMANTIC', expectedDocIds: [MOCK_IDS.doc] }] });
    const updated = await evalApi.updateQuestion(added[0].id, { query: '已编辑题目', category: 'KEYWORD', expectedDocIds: [MOCK_IDS.doc], expectedSnippet: '600元' });
    expect(updated.query).toBe('已编辑题目');
    expect(updated.category).toBe('KEYWORD');
    const deleted = await evalApi.deleteQuestion(added[0].id);
    expect(deleted.deleted).toBe(true);
  });

  it('serves backend metrics summary and timeseries', async () => {
    const summary = await metricsApi.summary();
    expect(summary.qa).toHaveProperty('retrievalHitRate');
    expect(summary.index).toHaveProperty('dlqSize');
    const series = await metricsApi.timeseries({ metric: 'queries', minutes: 60, bucketSeconds: 60 });
    expect(series.metric).toBe('queries');
    expect(series.points.length).toBeGreaterThan(0);
    expect(series.points[0]).toHaveProperty('value');
  });

  it('lists, renames and deletes server-side conversations', async () => {
    const events: StreamEvent[] = [];
    await streamQuery({ kbId: MOCK_IDS.kb, query: '一线城市出差住宿费每晚限额是多少？' }, { onEvent: (e) => events.push(e) });
    const meta = events.find((e) => e.type === 'meta');
    const sessionId = meta && meta.type === 'meta' && meta.sessionId ? meta.sessionId : '';
    const list = await queryApi.conversations(MOCK_IDS.kb, { page: 0, size: 10 });
    expect(list.items.some((c) => c.id === sessionId)).toBe(true);
    const renamed = await queryApi.renameConversation(sessionId, '差旅住宿咨询');
    expect(renamed.title).toBe('差旅住宿咨询');
    const afterRename = await queryApi.conversations(MOCK_IDS.kb, { page: 0, size: 10 });
    expect(afterRename.items.find((c) => c.id === sessionId)?.title).toBe('差旅住宿咨询');
    const deleted = await queryApi.deleteConversation(sessionId);
    expect(deleted.deleted).toBe(true);
    await expect(queryApi.conversation(sessionId)).rejects.toMatchObject({ code: 'RESOURCE_NOT_FOUND' });
  });

  it('serves graph relations, quality samples and annotations', async () => {
    const relations = await graphApi.relations(MOCK_IDS.kb, { page: 0, size: 10 });
    expect(relations.items.length).toBeGreaterThan(0);
    const detail = await graphApi.relation(relations.items[0].id);
    expect(detail.sourceEntity).toBeTruthy();
    expect(detail.sourceChunk?.content).toBeTruthy();
    const samples = await graphApi.qualitySamples(MOCK_IDS.kb, 10);
    expect(samples.entities.length).toBeGreaterThan(0);
    const annotated = await graphApi.annotateQuality(MOCK_IDS.kb, [
      { targetType: 'ENTITY', targetId: samples.entities[0].targetId, verdict: 'CORRECT' },
      { targetType: 'RELATION', targetId: samples.relations[0].targetId, verdict: 'INCORRECT', directionCorrect: false },
    ]);
    expect(annotated.saved).toBe(2);
    const quality = await graphApi.qualityResult(MOCK_IDS.kb, 10);
    expect(quality.source).toBe('human');
    expect(quality.entityAnnotatedCount).toBeGreaterThan(0);
  });

  it('dismisses a dead letter with a note without redelivering it', async () => {
    const dlq = await opsApi.listDeadLetters({ page: 0, size: 10 });
    const target = dlq.items[0];
    expect(target.resolved_at).toBeNull();

    const dismissed = await opsApi.dismissDeadLetter(target.id, '旧快照维度不兼容');
    expect(dismissed.status).toBe('DISMISSED');
    expect(dismissed.resolution).toBe('DISMISSED:alice:旧快照维度不兼容');

    const stats = await opsApi.deadLetterStats();
    expect(stats.unresolved).toBe(0);
    const after = await opsApi.listDeadLetters({ page: 0, size: 10 });
    expect(after.items[0].resolved_at).toBeTruthy();
    expect(after.items[0].resolution).toBe('DISMISSED:alice:旧快照维度不兼容');
    await expect(opsApi.dismissDeadLetter(target.id)).rejects.toMatchObject({ code: 'BUILD_STATE_INVALID' });
  });

  it('batch dismisses dead letters and reports per-item errors', async () => {
    const dlq = await opsApi.listDeadLetters({ page: 0, size: 10 });
    const batch = await opsApi.dismissDeadLettersBatch([dlq.items[0].id, 'missing-id'], '批量忽略');
    expect(batch.total).toBe(2);
    expect(batch.dismissed).toBe(1);
    expect(batch.results[0].status).toBe('DISMISSED');
    expect(batch.results[1].status).toBe('ERROR');
  });

  it('ignores an OPEN reconcile diff and removes it from partial index count', async () => {
    const before = await metricsApi.summary();
    expect(before.index.partialIndexCount).toBeGreaterThan(0);
    const diffs = await opsApi.listDiffs({ page: 0, size: 10 });
    const target = diffs.items.find((d) => d.status === 'OPEN')!;
    const ignored = await opsApi.ignoreDiff(target.id, '旧快照已废弃');
    expect(ignored.ignored).toBe(true);
    expect(ignored.status).toBe('IGNORED');
    const after = await opsApi.listDiffs({ page: 0, size: 10 });
    expect(after.items.find((d) => d.id === target.id)?.status).toBe('IGNORED');
    const summary = await metricsApi.summary();
    expect(summary.index.partialIndexCount).toBe(0);
    await expect(opsApi.ignoreDiff(target.id)).resolves.toMatchObject({ ignored: true, alreadyIgnored: true });
  });

  it('batch ignores reconcile diffs and reports per-item errors', async () => {
    const diffs = await opsApi.listDiffs({ page: 0, size: 10 });
    const target = diffs.items.find((d) => d.status === 'OPEN')!;
    const batch = await opsApi.ignoreDiffBatch([target.id, 'missing-id'], '批量忽略');
    expect(batch.total).toBe(2);
    expect(batch.ignored).toBe(1);
    expect(batch.results[0].status).toBe('IGNORED');
    expect(batch.results[1].status).toBe('ERROR');
  });

  it('serves dead-letter stats/batch redrive, diff repair, targeted rebuild, reparse and chunk stats', async () => {
    const stats = await opsApi.deadLetterStats();
    expect(stats.total).toBeGreaterThan(0);
    expect(stats.byEventType).toHaveProperty('LEXICAL_INDEX_BUILD');
    const dlq = await opsApi.listDeadLetters({ page: 0, size: 10 });
    const batch = await opsApi.redriveDeadLettersBatch([dlq.items[0].id]);
    expect(batch.total).toBe(1);
    expect(batch.delivered).toBe(1);

    const diffs = await opsApi.listDiffs({ page: 0, size: 10 });
    const repaired = await opsApi.repairDiff(diffs.items[0].id);
    expect(repaired.repaired).toBe(true);

    const rebuild = await opsApi.rebuildIndex({ kbId: MOCK_IDS.kb, snapshotId: MOCK_IDS.snapshot, store: 'LEXICAL' });
    expect(rebuild.rebuilt).toBe(true);

    const detail = await documentsApi.get(MOCK_IDS.doc);
    const reparse = await documentsApi.reparse(MOCK_IDS.doc, detail.activeRevision!.id);
    expect(reparse.parseStatus).toBe('PARSED');
    const sync = await documentsApi.sourceSync(MOCK_IDS.doc);
    expect(sync.checked).toBe(false);

    const chunks = await documentsApi.chunks(MOCK_IDS.doc);
    const chunkDetail = await chunksApi.get(chunks[0].id);
    expect(chunkDetail.document?.id).toBe(MOCK_IDS.doc);
    const chunkStats = await chunksApi.stats(chunks[0].id);
    expect(chunkStats.citedCount).toBeGreaterThanOrEqual(0);
  });
});

describe('contract: audit remediation endpoints', () => {
  it('supports KB search, counts, recycle bin restore and description/chunkConfig', async () => {
    const found = await kbApi.list({ q: '制度', page: 0, size: 10 });
    expect(found.items.some((k) => k.id === MOCK_IDS.kb)).toBe(true);
    const counts = await kbApi.documentCounts();
    expect(counts[MOCK_IDS.kb]).toBeGreaterThanOrEqual(1);
    const created = await kbApi.create({ name: '回收站测试空间', description: '说明', chunkConfig: { windowTokens: 300 } });
    expect(created.description).toBe('说明');
    expect(created.chunkConfig).toEqual({ windowTokens: 300 });
    await kbApi.remove(created.id, true, '测试归档原因');
    const deleted = await kbApi.deleted();
    expect(deleted.some((k) => k.id === created.id)).toBe(true);
    const restored = await kbApi.restore(created.id);
    expect(restored.restored).toBe(true);
    const after = await kbApi.list({ q: '回收站测试空间', page: 0, size: 10 });
    expect(after.items.some((k) => k.id === created.id)).toBe(true);
  });

  it('serves document summaries, revision chunks and raw text', async () => {
    const summaries = await kbApi.documentSummaries(MOCK_IDS.kb, { page: 0, size: 10, q: '差旅' });
    expect(summaries.items.length).toBeGreaterThan(0);
    expect(summaries.items[0]).toHaveProperty('chunkCount');
    expect(summaries.items[0].parseStatus).toBe('READY');
    const detail = await documentsApi.get(MOCK_IDS.doc);
    const revChunks = await documentsApi.chunksByRevision(MOCK_IDS.doc, detail.activeRevision!.id);
    expect(revChunks.length).toBeGreaterThan(0);
    const raw = await documentsApi.rawText(MOCK_IDS.doc, detail.activeRevision!.id);
    expect(raw.text).toContain('600元');
  });

  it('serves graph overview with approved relations and filtered relation list', async () => {
    const overview = await graphApi.overview(MOCK_IDS.kb, 100, 300);
    expect(overview.nodes.length).toBeGreaterThanOrEqual(2);
    expect(overview.edges.length).toBeGreaterThanOrEqual(1);
    expect(overview.totalRelations).toBeGreaterThanOrEqual(1);
    const filtered = await graphApi.relations(MOCK_IDS.kb, { page: 0, size: 10, q: '订单' });
    expect(filtered.items.every((r) => `${r.sourceName}${r.targetName}${r.type}${r.id}`.includes('订单'))).toBe(true);
    const merges = await graphApi.merges(MOCK_IDS.kb);
    expect(Array.isArray(merges)).toBe(true);
  });

  it('serves structured tables, global search and gray thresholds', async () => {
    const tables = await structuredApi.tables(MOCK_IDS.kb);
    expect(tables.length).toBeGreaterThan(0);
    expect(tables[0].columns.length).toBeGreaterThan(0);
    const global = await globalApi.search('600元', 8);
    expect(global.chunks.length).toBeGreaterThan(0);
    expect(global.chunks[0]).toHaveProperty('kbName');
    const thresholds = await deploymentsApi.grayThresholds();
    expect(thresholds.minHitRate).toBe(0.8);
    expect(thresholds.windowSeconds).toBe(900);
  });

  it('scopes eval questions to a knowledge space while keeping the legacy listing compatible', async () => {
    const created = await evalApi.addQuestions({
      kbId: MOCK_IDS.kb,
      version: 'v1',
      questions: [{ query: '本空间新题', category: 'SEMANTIC', expectedDocIds: [MOCK_IDS.doc], expectedSnippet: '600元' }],
    });
    expect(created[0].kbId).toBe(MOCK_IDS.kb);
    const scoped = await evalApi.listQuestions({ kbId: MOCK_IDS.kb, version: 'v1', page: 0, size: 50 });
    expect(scoped.items.every((q) => q.kbId === MOCK_IDS.kb)).toBe(true);
    expect(scoped.items.some((q) => q.query === '本空间新题')).toBe(true);
    const otherKb = await evalApi.listQuestions({ kbId: 'other-kb', version: 'v1', page: 0, size: 50 });
    expect(otherKb.total).toBe(0);
    const removed = await evalApi.deleteQuestion(created[0].id);
    expect(removed.deleted).toBe(true);
  });

  it('filters failed samples by kbId and promotes only selected ids', async () => {
    const now = new Date().toISOString();
    state.failedSamples.push(
      { id: 'fs-a', trace_id: 't-a', kb_id: MOCK_IDS.kb, query: '样本A', answer: 'a', citations: [], reason: 'negative_feedback', created_at: now, promoted_question_id: null },
      { id: 'fs-b', trace_id: 't-b', kb_id: 'other-kb', query: '样本B', answer: 'b', citations: [], reason: 'negative_feedback', created_at: now, promoted_question_id: null },
    );
    const listed = await evalApi.listFailedSamples({ kbId: MOCK_IDS.kb, page: 0, size: 10 });
    expect(listed.items.every((s) => s.kb_id === MOCK_IDS.kb)).toBe(true);
    const promoted = await evalApi.promoteFailedSamples(['fs-a']);
    expect(promoted).toHaveLength(1);
    expect(promoted[0].query).toBe('样本A');
    expect(state.failedSamples.find((s) => s.id === 'fs-b')?.promoted_question_id).toBeNull();
  });
});
