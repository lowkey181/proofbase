package com.example.kb.index.consistency;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.Hashing;
import com.example.kb.common.KbException;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.Kb;
import com.example.kb.domain.RelationRecord;
import com.example.kb.domain.Snapshot;
import com.example.kb.index.SnapshotIndexer;
import com.example.kb.index.lexical.LexicalIndex;
import com.example.kb.index.vector.VectorIndex;
import com.example.kb.observability.MetricsService;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.GraphRepository;
import com.example.kb.repository.OpsRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * I-08 / O-06 对账：按 (document_id, revision) 比较期望的分块数和内容校验和
 * 与向量、词法、图谱存储中的实际状态；差异写入 reconcile_diff，
 * 并通过 outbox 就地修复，让各存储收敛且不删除在线快照索引。
 * 已删除文档的期望条目数为 0，重建/修复不会让它复活。
 */
@Service
public class Reconciler {

    private static final Logger log = LoggerFactory.getLogger(Reconciler.class);

    private final CatalogRepository catalog;
    private final ContentRepository content;
    private final BuildRepository builds;
    private final SnapshotIndexer snapshotIndexer;
    private final VectorIndex vectorIndex;
    private final LexicalIndex lexicalIndex;
    private final GraphRepository graphRepo;
    private final OpsRepository ops;
    private final OutboxService outbox;
    private final OutboxDispatcher dispatcher;
    private final MetricsService metrics;
    private final ExecutorService executor;

    public Reconciler(CatalogRepository catalog, ContentRepository content, BuildRepository builds,
                      SnapshotIndexer snapshotIndexer, VectorIndex vectorIndex, LexicalIndex lexicalIndex,
                      GraphRepository graphRepo, OpsRepository ops, OutboxService outbox, OutboxDispatcher dispatcher,
                      MetricsService metrics, ExecutorService executor) {
        this.catalog = catalog;
        this.content = content;
        this.builds = builds;
        this.snapshotIndexer = snapshotIndexer;
        this.vectorIndex = vectorIndex;
        this.lexicalIndex = lexicalIndex;
        this.graphRepo = graphRepo;
        this.ops = ops;
        this.outbox = outbox;
        this.dispatcher = dispatcher;
        this.metrics = metrics;
        this.executor = executor;
    }

    public String start(String kbId, boolean async) {
        String runId = ops.insertReconcileRun(kbId, "RUNNING");
        if (async) {
            executor.submit(() -> {
                try {
                    execute(runId, kbId);
                } catch (Exception e) {
                    log.warn("reconcile run failed runId={} error={}", runId, e.getMessage());
                    ops.finishReconcileRun(runId, "FAILED", 0);
                }
            });
        } else {
            execute(runId, kbId);
        }
        return runId;
    }

    public Map<String, Object> execute(String runId, String kbId) {
        int diffCount = 0;
        Set<String> repairTargets = new LinkedHashSet<>();
        Set<String> graphRepairTargets = new LinkedHashSet<>();
        List<Kb> kbs = new ArrayList<>();
        if (kbId == null || kbId.isBlank()) {
            kbs.addAll(catalog.listKbs());
        } else {
            kbs.add(catalog.findKb(kbId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "知识空间不存在")));
        }
        boolean lexicalHealthy = lexicalIndex.healthy();
        for (Kb kb : kbs) {
            for (Snapshot snapshot : builds.listSnapshotsByKb(kb.id())) {
                if ("PURGED".equals(snapshot.status()) || "BUILDING".equals(snapshot.status())
                        || (snapshot.metrics() != null && Boolean.TRUE.equals(snapshot.metrics().get("purged")))) {
                    continue;
                }
                if (!snapshotIndexer.vectorDimensionsCompatible(kb.id(), snapshot.id())) {
                    log.warn("reconcile skipped snapshot with incompatible vector dimensions kb={} snapshot={}",
                            kb.id(), snapshot.id());
                    continue;
                }
                Map<String, String> targets = snapshotIndexer.targetRevisions(snapshot);
                if (targets.isEmpty()) {
                    continue;
                }
                boolean vectorExists = vectorIndex.indexExists(kb.id(), snapshot.id());
                Set<String> allChunkIds = new HashSet<>();
                for (Map.Entry<String, String> e : targets.entrySet()) {
                    String docId = e.getKey();
                    String revId = e.getValue();
                    List<Chunk> leaf = expectedLeafChunks(docId, revId);
                    for (Chunk c : content.findChunksByRevision(revId)) {
                        allChunkIds.add(c.id());
                    }
                    int expectedCount = leaf.size();
                    String expectedChecksum = checksum(leaf);

                    int actualVector = vectorIndex.countByDocument(kb.id(), snapshot.id(), docId);
                    String vectorChecksum = vectorIndex.checksumByDocument(kb.id(), snapshot.id(), docId);
                    String vectorDiff = diffType(actualVector, vectorChecksum, expectedCount, expectedChecksum, vectorExists);
                    if (vectorDiff != null) {
                        ops.insertReconcileDiff(runId, snapshot.id(), docId, revId, "VECTOR", vectorDiff, "OPEN",
                                "expectedCount=" + expectedCount + ",actualCount=" + actualVector);
                        diffCount++;
                        repairTargets.add(kb.id() + "|" + snapshot.id() + "|" + docId);
                        metrics.increment("reconcile_diffs", "store", "VECTOR", "type", vectorDiff);
                    }
                    if (lexicalHealthy) {
                        try {
                            int actualLexical = lexicalIndex.countByDocument(kb.id(), snapshot.id(), docId);
                            String lexicalChecksum = lexicalIndex.checksumByDocument(kb.id(), snapshot.id(), docId);
                            String lexicalDiff = diffType(actualLexical, lexicalChecksum, expectedCount, expectedChecksum, lexicalIndex.indexExists(kb.id(), snapshot.id()));
                            if (lexicalDiff != null) {
                                ops.insertReconcileDiff(runId, snapshot.id(), docId, revId, "LEXICAL", lexicalDiff, "OPEN",
                                        "expectedCount=" + expectedCount + ",actualCount=" + actualLexical);
                                diffCount++;
                                repairTargets.add(kb.id() + "|" + snapshot.id() + "|" + docId);
                                metrics.increment("reconcile_diffs", "store", "LEXICAL", "type", lexicalDiff);
                            }
                        } catch (RuntimeException ex) {
                            lexicalHealthy = false;
                            log.info("lexical store unavailable during reconcile, skipping remaining lexical checks");
                        }
                    }
                }
                // 图谱存储：该快照的关系必须指向未删除文档的分块
                for (RelationRecord r : graphRepo.listRelationsByKb(kb.id())) {
                    if (snapshot.id().equals(r.snapshotId())
                            && !allChunkIds.contains(r.sourceChunkId())) {
                        ops.insertReconcileDiff(runId, snapshot.id(), null, null, "GRAPH", "EXTRA", "OPEN",
                                "relation " + r.id() + " references missing chunk " + r.sourceChunkId());
                        diffCount++;
                        graphRepairTargets.add(kb.id() + "|" + snapshot.id());
                        metrics.increment("reconcile_diffs", "store", "GRAPH", "type", "EXTRA");
                    }
                }
            }
        }
        // 修复：通过 outbox 做定向就地修复（绝不删除在线快照索引）
        for (String target : repairTargets) {
            String[] parts = target.split("\\|");
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("kbId", parts[0]);
            payload.put("snapshotId", parts[1]);
            if (parts.length > 2 && !parts[2].isBlank()) {
                payload.put("docId", parts[2]);
            }
            String eventId = outbox.enqueue(target, "RECONCILE_REPAIR", payload);
            dispatcher.dispatchEvent(eventId);
        }
        for (String target : graphRepairTargets) {
            String[] parts = target.split("\\|");
            String eventId = outbox.enqueue(target, "GRAPH_REBUILD", Map.of("kbId", parts[0], "snapshotId", parts[1]));
            dispatcher.dispatchEvent(eventId);
        }
        int repairedDiffs = 0;
        for (Map<String, Object> diff : ops.listDiffsByRun(runId)) {
            if ("REPAIRED".equals(diff.get("status"))) {
                continue;
            }
            String snapshotId = str(diff.get("snapshot_id"));
            if (snapshotId == null) {
                snapshotId = resolveSnapshotForDiff(diff);
            }
            if (snapshotId != null && verifyRepair(diff, snapshotId)) {
                ops.markDiffRepaired(String.valueOf(diff.get("id")));
                repairedDiffs++;
            }
        }
        ops.finishReconcileRun(runId, "SUCCEEDED", diffCount);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("runId", runId);
        result.put("status", "SUCCEEDED");
        result.put("diffCount", diffCount);
        result.put("repairedDiffs", repairedDiffs);
        return result;
    }

    private String resolveSnapshotForDiff(Map<String, Object> diff) {
        String docId = str(diff.get("document_id"));
        if ("GRAPH".equals(str(diff.get("store_type")))) {
            String relationId = relationIdFromDetail(str(diff.get("detail")));
            if (relationId != null) {
                return graphRepo.findRelation(relationId).map(RelationRecord::snapshotId).orElse(null);
            }
            return null;
        }
        if (docId == null) {
            return null;
        }
        DocumentRecord doc = catalog.findDocument(docId, true).orElse(null);
        if (doc == null) {
            return null;
        }
        String revId = str(diff.get("revision_id"));
        for (Snapshot snapshot : builds.listSnapshotsByKb(doc.kbId())) {
            if ("PURGED".equals(snapshot.status())) {
                continue;
            }
            String target = snapshotIndexer.targetRevisions(snapshot).get(docId);
            if (target != null && (revId == null || revId.equals(target))) {
                return snapshot.id();
            }
        }
        return null;
    }

    /** O-06：派发修复事件后，重新检查某条差异对应的存储实际状态。 */
    public boolean verifyRepair(Map<String, Object> diff, String snapshotId) {
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElse(null);
        if (snapshot == null || "PURGED".equals(snapshot.status())) {
            return false;
        }
        String kbId = snapshot.kbId();
        String store = diff.get("store_type") == null ? "VECTOR" : String.valueOf(diff.get("store_type")).toUpperCase();
        if ("GRAPH".equals(store)) {
            String relationId = relationIdFromDetail(str(diff.get("detail")));
            if (relationId == null) {
                return false;
            }
            RelationRecord rel = graphRepo.findRelation(relationId).orElse(null);
            if (rel == null) {
                return true;
            }
            if (!snapshotId.equals(rel.snapshotId())) {
                return false;
            }
            Set<String> chunkIds = snapshotChunkIds(snapshot);
            return chunkIds.contains(rel.sourceChunkId());
        }
        String docId = str(diff.get("document_id"));
        if (docId == null) {
            return false;
        }
        String revId = snapshotIndexer.targetRevisions(snapshot).get(docId);
        List<Chunk> expected = revId == null ? List.of() : expectedLeafChunks(docId, revId);
        int expectedCount = expected.size();
        String expectedChecksum = checksum(expected);
        try {
            if ("VECTOR".equals(store)) {
                int actual = vectorIndex.countByDocument(kbId, snapshotId, docId);
                String actualChecksum = vectorIndex.checksumByDocument(kbId, snapshotId, docId);
                return diffType(actual, actualChecksum, expectedCount, expectedChecksum,
                        vectorIndex.indexExists(kbId, snapshotId)) == null;
            }
            if ("LEXICAL".equals(store)) {
                int actual = lexicalIndex.countByDocument(kbId, snapshotId, docId);
                String actualChecksum = lexicalIndex.checksumByDocument(kbId, snapshotId, docId);
                return diffType(actual, actualChecksum, expectedCount, expectedChecksum,
                        lexicalIndex.indexExists(kbId, snapshotId)) == null;
            }
        } catch (RuntimeException e) {
            log.warn("repair verification failed kb={} snapshot={} store={} error={}", kbId, snapshotId, store, e.getMessage());
            return false;
        }
        return false;
    }

    private Set<String> snapshotChunkIds(Snapshot snapshot) {
        Set<String> ids = new HashSet<>();
        for (Map.Entry<String, String> e : snapshotIndexer.targetRevisions(snapshot).entrySet()) {
            DocumentRecord doc = catalog.findDocument(e.getKey(), false).orElse(null);
            if (doc == null) {
                continue;
            }
            for (Chunk c : content.findChunksByRevision(e.getValue())) {
                ids.add(c.id());
            }
        }
        return ids;
    }

    private List<Chunk> expectedLeafChunks(String docId, String revId) {
        DocumentRecord doc = catalog.findDocument(docId, false).orElse(null);
        if (doc == null || revId == null) {
            return List.of();
        }
        List<Chunk> chunks = content.findChunksByRevision(revId);
        Set<String> parentIds = new HashSet<>();
        for (Chunk c : chunks) {
            if (c.parentChunkId() != null) {
                parentIds.add(c.parentChunkId());
            }
        }
        return chunks.stream().filter(c -> !parentIds.contains(c.id())).toList();
    }

    private static String relationIdFromDetail(String detail) {
        if (detail == null || !detail.startsWith("relation ")) {
            return null;
        }
        int space = detail.indexOf(' ', "relation ".length());
        return space > 0 ? detail.substring("relation ".length(), space) : detail.substring("relation ".length());
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String diffType(int actualCount, String actualChecksum, int expectedCount, String expectedChecksum,
                                   boolean exists) {
        if (expectedCount == 0 && actualCount == 0) {
            return null;
        }
        if (!exists && expectedCount > 0) {
            return "MISSING";
        }
        if (actualCount < expectedCount) {
            return "MISSING";
        }
        if (actualCount > expectedCount) {
            return "EXTRA";
        }
        if (actualChecksum == null || !actualChecksum.equals(expectedChecksum)) {
            return "CHECKSUM";
        }
        return null;
    }

    public static String checksum(List<Chunk> chunks) {
        List<Chunk> sorted = new ArrayList<>(chunks);
        sorted.sort(Comparator.comparing(Chunk::id));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sorted.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            Chunk c = sorted.get(i);
            sb.append(c.id()).append(':').append(Hashing.md5Hex(c.content() == null ? "" : c.content()));
        }
        return Hashing.md5Hex(sb.toString());
    }
}
