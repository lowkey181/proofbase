package com.example.kb.index.consistency;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.Json;
import com.example.kb.common.KbException;
import com.example.kb.common.Masking;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.AclEntry;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRevision;
import com.example.kb.domain.EntityRecord;
import com.example.kb.domain.RelationRecord;
import com.example.kb.domain.Snapshot;
import com.example.kb.graph.GraphBuilder;
import com.example.kb.index.IndexEntry;
import com.example.kb.index.SnapshotIndexer;
import com.example.kb.index.graph.Neo4jGraphIndex;
import com.example.kb.index.lexical.LexicalIndex;
import com.example.kb.index.vector.VectorIndex;
import com.example.kb.observability.MetricsService;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.GraphRepository;
import com.example.kb.repository.OpsRepository;
import com.example.kb.repository.OutboxRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * I-07 / I-11 异步 outbox 分发器：指数退避重试、超过最大重试次数进死信、
 * 幂等消费（processed_event + upsert 语义），以及供构建阶段使用的同步 dispatchEvent，
 * 让构建阶段能等自己的事件完成而又不绕过 outbox（H-11）。
 */
@Component
public class OutboxDispatcher {

    private static final Logger log = LoggerFactory.getLogger(OutboxDispatcher.class);

    /** 可选依赖（Neo4j 图谱镜像）不可用时抛出：跳过该事件而不是进死信。 */
    static final class DegradeException extends RuntimeException {
        DegradeException(String message) {
            super(message);
        }
    }

    /**
     * 让定时轮询和构建阶段的同步派发串行处理事件，避免同一个事件被两个线程同时处理
     * （会并发对快照索引表做 DROP/CREATE 发生竞争）。
     */
    private final java.util.concurrent.locks.ReentrantLock dispatchLock = new java.util.concurrent.locks.ReentrantLock();

    private final OutboxRepository repo;
    private final SnapshotIndexer snapshotIndexer;
    private final VectorIndex vectorIndex;
    private final LexicalIndex lexicalIndex;
    private final Neo4jGraphIndex neo4j;
    private final BuildRepository builds;
    private final CatalogRepository catalog;
    private final ContentRepository content;
    private final GraphRepository graphRepo;
    private final OpsRepository opsRepo;
    private final KbProperties props;
    private final MetricsService metrics;
    private final GraphBuilder graphBuilder;
    private final String workerId = "worker-" + java.util.UUID.randomUUID();

    public OutboxDispatcher(OutboxRepository repo, SnapshotIndexer snapshotIndexer, VectorIndex vectorIndex,
                            LexicalIndex lexicalIndex, Neo4jGraphIndex neo4j, BuildRepository builds,
                            CatalogRepository catalog, ContentRepository content, GraphRepository graphRepo,
                            OpsRepository opsRepo, KbProperties props, MetricsService metrics, GraphBuilder graphBuilder) {
        this.repo = repo;
        this.snapshotIndexer = snapshotIndexer;
        this.vectorIndex = vectorIndex;
        this.lexicalIndex = lexicalIndex;
        this.neo4j = neo4j;
        this.builds = builds;
        this.catalog = catalog;
        this.content = content;
        this.graphRepo = graphRepo;
        this.opsRepo = opsRepo;
        this.props = props;
        this.metrics = metrics;
        this.graphBuilder = graphBuilder;
    }

    @Scheduled(fixedDelayString = "${kb.outbox.poll-interval-ms:1000}")
    public void scheduledDispatch() {
        if (!props.getOutbox().isEnabled()) {
            return;
        }
        try {
            dispatchOnce();
        } catch (Exception e) {
            log.debug("outbox dispatch skipped: {}", Masking.mask(e.getMessage()));
        }
    }

    public int dispatchOnce() {
        if (!dispatchLock.tryLock()) {
            return 0;
        }
        try {
            List<Map<String, Object>> due = repo.claimDue(Math.max(1, props.getOutbox().getBatchSize()), workerId,
                    props.getOutbox().getLeaseSeconds());
            int ok = 0;
            for (Map<String, Object> event : due) {
                if (processEvent(event)) {
                    ok++;
                }
            }
            return ok;
        } finally {
            dispatchLock.unlock();
        }
    }

    /** 立即处理一个事件；投递成功返回 true。 */
    public boolean dispatchEvent(String eventId) {
        dispatchLock.lock();
        try {
            List<Map<String, Object>> claimed = repo.claimEvent(eventId, workerId, props.getOutbox().getLeaseSeconds());
            if (!claimed.isEmpty()) {
                return processEvent(claimed.get(0));
            }
            Map<String, Object> event = repo.findEvent(eventId).orElse(null);
            if (event == null) {
                return false;
            }
            return "SENT".equals(String.valueOf(event.get("status")));
        } finally {
            dispatchLock.unlock();
        }
    }

    private boolean processEvent(Map<String, Object> event) {
        String id = String.valueOf(event.get("id"));
        String type = String.valueOf(event.get("event_type"));
        String aggregateId = event.get("aggregate_id") == null ? null : String.valueOf(event.get("aggregate_id"));
        String payloadJson = event.get("payload") == null ? "{}" : String.valueOf(event.get("payload"));
        int retryCount = event.get("retry_count") instanceof Number n ? n.intValue() : 0;
        try {
            if (repo.isProcessed(id, "dispatcher")) {
                repo.markSent(id);
                return true;
            }
            Map<String, Object> payload = Json.toMap(payloadJson);
            handle(type, aggregateId, payload);
            repo.tryMarkProcessed(id, "dispatcher");
            repo.markSent(id);
            repo.resolveDeadLettersByEvent(id, "DELIVERED");
            return true;
        } catch (DegradeException e) {
            String msg = Masking.mask(e.getMessage());
            metrics.increment("graph_sync_degraded_total", "store", "graph");
            repo.markSkipped(id, msg);
            repo.resolveDeadLettersByEvent(id, "SKIPPED_DEPENDENCY_UNAVAILABLE");
            log.warn("outbox event deferred without dead-letter id={} type={} reason={}", id, type, msg);
            return false;
        } catch (Exception e) {
            String msg = Masking.mask(e.getMessage());
            int nextRetry = retryCount + 1;
            metrics.increment(MetricsService.FAILED_UPDATES, "store", "outbox");
            int maxRetry = props.getOutbox().getMaxRetry();
            if (nextRetry > maxRetry) {
                repo.markFailed(id, msg);
                repo.insertDeadLetter(id, type + ": " + msg);
                log.warn("outbox event dead-lettered id={} type={} reason={}", id, type, msg);
            } else {
                Duration base = props.getOutbox().getBaseDelay();
                Duration max = props.getOutbox().getMaxDelay();
                long delayMs = (long) (base.toMillis() * Math.pow(2, Math.max(0, nextRetry - 1)));
                delayMs = Math.min(delayMs, max.toMillis());
                repo.markRetry(id, nextRetry, Instant.now().plusMillis(delayMs), msg);
                log.debug("outbox event retry scheduled id={} type={} retry={} delayMs={} error={}", id, type, nextRetry, delayMs, msg);
            }
            return false;
        }
    }

    private void handle(String type, String aggregateId, Map<String, Object> payload) {
        switch (type) {
            case "INDEX_BUILD" -> handleIndexBuild(payload);
            case "LEXICAL_INDEX_BUILD" -> snapshotIndexer.buildLexicalIndex(str(payload.get("kbId")), str(payload.get("snapshotId")));
            case "DOC_DELETE" -> handleDocDelete(payload);
            case "ACL_SYNC" -> handleAclSync(payload);
            case "ES_ALIAS_SWITCH" -> lexicalIndex.setAlias(str(payload.get("kbId")), str(payload.get("snapshotId")));
            case "GRAPH_SYNC" -> handleGraphSync(payload);
            case "RECONCILE_REPAIR" -> handleReconcileRepair(payload);
            case "GRAPH_REBUILD" -> handleGraphRebuild(str(payload.get("kbId")), str(payload.get("snapshotId")));
            case "SNAPSHOT_PURGE" -> handleSnapshotPurge(str(payload.get("kbId")), str(payload.get("snapshotId")));
            default -> throw new KbException(ErrorCode.VALIDATION_FAILED, "未知 outbox 事件类型: " + type);
        }
    }

    private void handleReconcileRepair(Map<String, Object> payload) {
        String kbId = str(payload.get("kbId"));
        String snapshotId = str(payload.get("snapshotId"));
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElse(null);
        if (snapshot == null || isPurged(snapshot)) {
            return;
        }
        if (!snapshotIndexer.vectorDimensionsCompatible(kbId, snapshotId)) {
            log.warn("reconcile repair skipped snapshot with incompatible vector dimensions kb={} snapshot={}",
                    kbId, snapshotId);
            return;
        }
        String docId = str(payload.get("docId"));
        if (docId != null && !docId.isBlank()) {
            snapshotIndexer.repairDocument(kbId, snapshotId, docId);
        } else {
            snapshotIndexer.repairSnapshot(kbId, snapshotId);
        }
    }

    private void handleIndexBuild(Map<String, Object> payload) {
        String kbId = str(payload.get("kbId"));
        String snapshotId = str(payload.get("snapshotId"));
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElse(null);
        if (snapshot == null || isPurged(snapshot)) {
            return;
        }
        snapshotIndexer.buildVectorIndex(kbId, snapshotId);
        try {
            snapshotIndexer.buildLexicalIndex(kbId, snapshotId);
        } catch (RuntimeException e) {
            // 词法路径降级，但快照仍可通过向量路径使用（R-03）
            metrics.increment("partial_index_writes", "store", "lexical");
            repo.enqueue(kbId + ":" + snapshotId, "LEXICAL_INDEX_BUILD", Map.of("kbId", kbId, "snapshotId", snapshotId));
            log.warn("lexical index build degraded kb={} snapshot={} error={}", kbId, snapshotId, Masking.mask(e.getMessage()));
        }
    }

    private void handleDocDelete(Map<String, Object> payload) {
        String docId = str(payload.get("docId"));
        String kbId = str(payload.get("kbId"));
        vectorIndex.deleteByDocumentAllSnapshots(kbId, docId);
        lexicalIndex.deleteByDocumentAllSnapshots(kbId, docId);
        List<String> chunkIds = new ArrayList<>();
        for (DocumentRevision rev : catalog.listRevisions(docId)) {
            for (Chunk c : content.findChunksByRevision(rev.id())) {
                chunkIds.add(c.id());
                graphRepo.deleteRelationsByChunk(c.id());
            }
        }
        try {
            neo4j.deleteByChunkIds(kbId, chunkIds);
        } catch (RuntimeException e) {
            log.warn("neo4j delete degraded kb={} doc={} error={}", kbId, docId, Masking.mask(e.getMessage()));
        }
    }

    private void handleAclSync(Map<String, Object> payload) {
        String kbId = str(payload.get("kbId"));
        String docId = str(payload.get("docId"));
        String aclJson = payload.get("acl") == null ? "[]" : String.valueOf(payload.get("acl"));
        List<AclEntry> acl = Json.toList(aclJson, AclEntry.class);
        List<String> principalKeys = new ArrayList<>();
        for (AclEntry e : acl) {
            principalKeys.add(e.principalKey());
        }
        for (Snapshot snapshot : builds.listSnapshotsByKb(kbId)) {
            if ("PURGED".equals(snapshot.status()) || "BUILDING".equals(snapshot.status())) {
                continue;
            }
            if (vectorIndex.indexExists(kbId, snapshot.id())) {
                vectorIndex.updateAcl(kbId, snapshot.id(), docId, principalKeys, aclJson);
            }
            if (lexicalIndex.indexExists(kbId, snapshot.id())) {
                lexicalIndex.updateAcl(kbId, snapshot.id(), docId, principalKeys, aclJson);
            }
        }
    }

    private void handleGraphRebuild(String kbId, String snapshotId) {
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElse(null);
        if (snapshot == null || "PURGED".equals(snapshot.status())) {
            return;
        }
        List<IndexEntry> entries = snapshotIndexer.loadEntries(kbId, snapshotId);
        List<Chunk> chunks = new ArrayList<>();
        for (IndexEntry e : entries) {
            chunks.add(e.chunk());
        }
        GraphBuilder.GraphBuildResult result = graphBuilder.buildForSnapshot(kbId, snapshotId, chunks);
        for (String eventId : result.eventIds()) {
            dispatchEvent(eventId);
        }
    }

    private void handleSnapshotPurge(String kbId, String snapshotId) {
        vectorIndex.dropSnapshotIndex(kbId, snapshotId);
        lexicalIndex.dropSnapshotIndex(kbId, snapshotId);
        graphRepo.deleteRelationsBySnapshot(kbId, snapshotId);
        graphRepo.deleteUnusedEntities(kbId);
        builds.markArtifactsPurged(snapshotId);
        builds.markSnapshotPurged(snapshotId, Instant.now());
        opsRepo.ignoreOpenDiffsBySnapshot(snapshotId);
    }

    private static boolean isPurged(Snapshot snapshot) {
        return "PURGED".equals(snapshot.status())
                || (snapshot.metrics() != null && Boolean.TRUE.equals(snapshot.metrics().get("purged")));
    }

    private void handleGraphSync(Map<String, Object> payload) {
        String kbId = str(payload.get("kbId"));
        if (!props.getGraph().isSyncEnabled()) {
            log.debug("graph sync disabled, skipping event kb={}", kbId);
            return;
        }
        if (!neo4j.healthy()) {
            // Neo4j 只是可选镜像：整条事件记为跳过，不要逐条重试进死信队列。
            throw new DegradeException("neo4j unavailable: graph mirror sync deferred");
        }
        String kind = str(payload.get("kind"));
        if ("snapshot".equals(kind)) {
            String snapshotId = str(payload.get("snapshotId"));
            if (kbId == null || snapshotId == null) {
                return;
            }
            Snapshot snapshot = builds.findSnapshot(snapshotId).orElse(null);
            if (snapshot == null || "PURGED".equals(snapshot.status())) {
                return;
            }
            List<RelationRecord> relations = graphRepo.listRelationsByKb(kbId, snapshotId);
            Set<String> entityIds = new LinkedHashSet<>();
            for (RelationRecord r : relations) {
                if (!"APPROVED".equals(r.reviewStatus())) {
                    continue;
                }
                neo4j.syncRelation(kbId, r);
                entityIds.add(r.sourceId());
                entityIds.add(r.targetId());
            }
            for (String entityId : entityIds) {
                graphRepo.findEntity(entityId).ifPresent(e -> neo4j.syncEntity(kbId, e));
            }
        } else if ("entity".equals(kind)) {
            EntityRecord e = Json.fromJson(Json.toJson(payload.get("entity")), EntityRecord.class);
            neo4j.syncEntity(kbId, e);
        } else if ("relation".equals(kind)) {
            RelationRecord r = Json.fromJson(Json.toJson(payload.get("relation")), RelationRecord.class);
            neo4j.syncRelation(kbId, r);
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
