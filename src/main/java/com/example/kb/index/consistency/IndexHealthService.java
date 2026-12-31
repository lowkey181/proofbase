package com.example.kb.index.consistency;

import com.example.kb.build.BuildService;
import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.Kb;
import com.example.kb.domain.Snapshot;
import com.example.kb.index.SnapshotIndexer;
import com.example.kb.index.graph.Neo4jGraphIndex;
import com.example.kb.index.lexical.LexicalIndex;
import com.example.kb.index.vector.VectorIndex;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.GraphRepository;
import com.example.kb.security.AclService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * I-09 索引健康：列出向量、词法和图谱存储中缺失、过期和 embedding 版本不匹配的条目，
 * 并按 kb/document/snapshot+store 粒度触发重建。
 */
@Service
public class IndexHealthService {

    private final CatalogRepository catalog;
    private final ContentRepository content;
    private final BuildRepository builds;
    private final VectorIndex vectorIndex;
    private final LexicalIndex lexicalIndex;
    private final GraphRepository graphRepo;
    private final Neo4jGraphIndex neo4j;
    private final SnapshotIndexer snapshotIndexer;
    private final OutboxService outbox;
    private final OutboxDispatcher dispatcher;
    private final BuildService buildService;
    private final AclService aclService;
    private final KbProperties props;

    public IndexHealthService(CatalogRepository catalog, ContentRepository content, BuildRepository builds,
                              VectorIndex vectorIndex, LexicalIndex lexicalIndex, GraphRepository graphRepo,
                              Neo4jGraphIndex neo4j, SnapshotIndexer snapshotIndexer, OutboxService outbox,
                              OutboxDispatcher dispatcher, BuildService buildService, AclService aclService,
                              KbProperties props) {
        this.catalog = catalog;
        this.content = content;
        this.builds = builds;
        this.vectorIndex = vectorIndex;
        this.lexicalIndex = lexicalIndex;
        this.graphRepo = graphRepo;
        this.neo4j = neo4j;
        this.snapshotIndexer = snapshotIndexer;
        this.outbox = outbox;
        this.dispatcher = dispatcher;
        this.buildService = buildService;
        this.aclService = aclService;
        this.props = props;
    }

    public Map<String, Object> health() {
        Instant now = Instant.now();
        Instant staleThreshold = now.minus(props.getIngest().getStaleThreshold());
        List<Map<String, Object>> missing = new ArrayList<>();
        List<Map<String, Object>> stale = new ArrayList<>();
        List<Map<String, Object>> versionMismatch = new ArrayList<>();
        for (DocumentRecord doc : catalog.listAllActiveDocuments()) {
            String revId = doc.activeRevisionId();
            Map<String, Object> base = new LinkedHashMap<>();
            base.put("docId", doc.id());
            base.put("kbId", doc.kbId());
            base.put("revisionId", revId);
            if (revId == null) {
                Map<String, Object> m = new LinkedHashMap<>(base);
                m.put("store", "VECTOR");
                m.put("type", "MISSING");
                m.put("reason", "no_active_revision");
                missing.add(m);
                continue;
            }
            String snapshotId = doc.indexSnapshotId();
            if (snapshotId == null) {
                snapshotId = vectorIndex.resolveActiveSnapshot(doc.kbId());
            }
            if (snapshotId == null) {
                Map<String, Object> m = new LinkedHashMap<>(base);
                m.put("store", "VECTOR");
                m.put("type", "MISSING");
                m.put("reason", "no_snapshot_index");
                missing.add(m);
                continue;
            }
            List<Chunk> chunks = content.findChunksByRevision(revId);
            Set<String> parents = new HashSet<>();
            for (Chunk c : chunks) {
                if (c.parentChunkId() != null) {
                    parents.add(c.parentChunkId());
                }
            }
            int expected = (int) chunks.stream().filter(c -> !parents.contains(c.id())).count();
            int actual = vectorIndex.countByDocument(doc.kbId(), snapshotId, doc.id());
            if (actual < expected) {
                Map<String, Object> m = new LinkedHashMap<>(base);
                m.put("store", "VECTOR");
                m.put("snapshotId", snapshotId);
                m.put("type", "MISSING");
                m.put("expected", expected);
                m.put("actual", actual);
                missing.add(m);
            }
            try {
                boolean lexicalExists = lexicalIndex.indexExists(doc.kbId(), snapshotId);
                int lexicalActual = lexicalExists ? lexicalIndex.countByDocument(doc.kbId(), snapshotId, doc.id()) : 0;
                if (!lexicalExists || lexicalActual < expected) {
                    Map<String, Object> m = new LinkedHashMap<>(base);
                    m.put("store", "LEXICAL");
                    m.put("snapshotId", snapshotId);
                    m.put("type", "MISSING");
                    m.put("reason", lexicalExists ? "count_mismatch" : "index_missing");
                    m.put("expected", expected);
                    m.put("actual", lexicalActual);
                    missing.add(m);
                }
            } catch (RuntimeException e) {
                Map<String, Object> m = new LinkedHashMap<>(base);
                m.put("store", "LEXICAL");
                m.put("snapshotId", snapshotId);
                m.put("type", "MISSING");
                m.put("reason", "lexical_unavailable");
                missing.add(m);
            }
            Instant sourceUpdated = sourceUpdatedAt(doc);
            Instant effectiveUpdated = sourceUpdated != null && sourceUpdated.isAfter(doc.updatedAt())
                    ? sourceUpdated : doc.updatedAt();
            if (doc.indexedAt() == null || doc.indexedAt().isBefore(effectiveUpdated)) {
                if (effectiveUpdated.isBefore(staleThreshold)) {
                    Map<String, Object> m = new LinkedHashMap<>(base);
                    m.put("snapshotId", snapshotId);
                    m.put("type", "STALE");
                    m.put("updatedAt", doc.updatedAt());
                    m.put("sourceUpdatedAt", sourceUpdated);
                    m.put("indexedAt", doc.indexedAt());
                    m.put("lagSeconds", Duration.between(effectiveUpdated, now).toSeconds());
                    stale.add(m);
                }
            }
        }
        String configuredVersion = props.model("embedding").versionTag();
        for (Kb kb : catalog.listKbs()) {
            String snapshotId = vectorIndex.resolveActiveSnapshot(kb.id());
            if (snapshotId == null) {
                continue;
            }
            for (String version : vectorIndex.embeddingVersions(kb.id(), snapshotId)) {
                if (!configuredVersion.equals(version)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("kbId", kb.id());
                    m.put("snapshotId", snapshotId);
                    m.put("store", "VECTOR");
                    m.put("indexVersion", version);
                    m.put("configuredVersion", configuredVersion);
                    m.put("type", "VERSION_MISMATCH");
                    versionMismatch.add(m);
                }
            }
        }
        boolean neo4jHealthy;
        try {
            neo4jHealthy = neo4j.healthy();
        } catch (Exception e) {
            neo4jHealthy = false;
        }
        List<Map<String, Object>> graphHealth = new ArrayList<>();
        for (Kb kb : catalog.listKbs()) {
            int entities = graphRepo.listEntitiesByKb(kb.id()).size();
            int relations = graphRepo.listRelationsByKb(kb.id()).size();
            Map<String, Object> gh = new LinkedHashMap<>();
            gh.put("kbId", kb.id());
            gh.put("entities", entities);
            gh.put("relations", relations);
            gh.put("neo4jAvailable", neo4jHealthy);
            graphHealth.add(gh);
            if (relations > 0 && !neo4jHealthy) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("kbId", kb.id());
                m.put("store", "GRAPH");
                m.put("type", "MISSING");
                m.put("reason", "neo4j_unavailable");
                missing.add(m);
            }
        }
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("missing", missing.size());
        counts.put("stale", stale.size());
        counts.put("versionMismatch", versionMismatch.size());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generatedAt", now);
        out.put("counts", counts);
        out.put("healthy", missing.isEmpty() && stale.isEmpty() && versionMismatch.isEmpty());
        out.put("missing", missing);
        out.put("stale", stale);
        out.put("versionMismatch", versionMismatch);
        out.put("graph", graphHealth);
        return out;
    }

    private static Instant sourceUpdatedAt(DocumentRecord doc) {
        if (doc.metadata() == null) {
            return null;
        }
        Object raw = doc.metadata().get("sourceUpdatedAt");
        if (raw == null) {
            return null;
        }
        try {
            return Instant.parse(String.valueOf(raw));
        } catch (Exception e) {
            return null;
        }
    }

    public String rebuild(String kbId, String documentId, Actor actor) {
        if (documentId != null && !documentId.isBlank()) {
            return buildService.rebuildDocument(documentId, actor);
        }
        return buildService.startBuild(kbId, "INCREMENTAL", actor);
    }

    /** I-09：对快照的单个存储做定向重建（不行则退回 kb/document 级重建）。 */
    public Map<String, Object> rebuildTargeted(String kbId, String snapshotId, String store, String documentId, Actor actor) {
        if (store == null || store.isBlank()) {
            String taskId = rebuild(kbId, documentId, actor);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("buildTaskId", taskId);
            return out;
        }
        String normalizedStore = store.trim().toUpperCase(java.util.Locale.ROOT);
        if (snapshotId == null || snapshotId.isBlank()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "按存储定向重建需要 snapshotId");
        }
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "快照不存在"));
        aclService.requireWriteKb(snapshot.kbId(), actor);
        if (kbId != null && !kbId.isBlank() && !snapshot.kbId().equals(kbId)) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "快照不属于该知识空间");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("snapshotId", snapshotId);
        out.put("kbId", snapshot.kbId());
        out.put("store", normalizedStore);
        switch (normalizedStore) {
            case "VECTOR" -> {
                snapshotIndexer.buildVectorIndex(snapshot.kbId(), snapshotId);
                out.put("rebuilt", true);
            }
            case "LEXICAL" -> {
                snapshotIndexer.buildLexicalIndex(snapshot.kbId(), snapshotId);
                out.put("rebuilt", true);
            }
            case "GRAPH" -> {
                String eventId = outbox.enqueue(snapshot.kbId() + "|" + snapshotId, "GRAPH_REBUILD",
                        Map.of("kbId", snapshot.kbId(), "snapshotId", snapshotId));
                boolean delivered = dispatcher.dispatchEvent(eventId);
                out.put("eventId", eventId);
                out.put("rebuilt", delivered);
            }
            default -> throw new KbException(ErrorCode.VALIDATION_FAILED, "store 只能为 VECTOR / LEXICAL / GRAPH");
        }
        return out;
    }
}
