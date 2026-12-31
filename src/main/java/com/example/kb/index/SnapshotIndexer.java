package com.example.kb.index;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.Hashing;
import com.example.kb.common.KbException;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.DocumentRevision;
import com.example.kb.domain.Snapshot;
import com.example.kb.index.lexical.LexicalIndex;
import com.example.kb.index.vector.VectorIndex;
import com.example.kb.observability.MetricsService;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 用分块行构建快照索引。快照索引名为 {kb_id}_{snapshot_id}；
 * 父分块不建索引（只索引叶子子分块，组装时通过 parent_chunk_id 取父分块）。
 */
@Service
public class SnapshotIndexer {

    private static final Logger log = LoggerFactory.getLogger(SnapshotIndexer.class);

    private final BuildRepository builds;
    private final CatalogRepository catalog;
    private final ContentRepository content;
    private final VectorIndex vectorIndex;
    private final LexicalIndex lexicalIndex;
    private final KbProperties props;
    private final MetricsService metrics;

    public SnapshotIndexer(BuildRepository builds, CatalogRepository catalog, ContentRepository content,
                           VectorIndex vectorIndex, LexicalIndex lexicalIndex, KbProperties props, MetricsService metrics) {
        this.builds = builds;
        this.catalog = catalog;
        this.content = content;
        this.vectorIndex = vectorIndex;
        this.lexicalIndex = lexicalIndex;
        this.props = props;
        this.metrics = metrics;
    }

    public Map<String, String> targetRevisions(Snapshot snapshot) {
        Map<String, String> out = new LinkedHashMap<>();
        Object raw = snapshot.metrics() == null ? null : snapshot.metrics().get("docRevisions");
        if (raw instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                out.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            }
        }
        if (out.isEmpty()) {
            for (DocumentRecord doc : catalog.listDocumentsByKb(snapshot.kbId(), false)) {
                if (doc.activeRevisionId() != null) {
                    out.put(doc.id(), doc.activeRevisionId());
                }
            }
        }
        return out;
    }

    public List<IndexEntry> loadEntries(String kbId, String snapshotId) {
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "快照不存在"));
        List<IndexEntry> entries = new ArrayList<>();
        for (Map.Entry<String, String> e : targetRevisions(snapshot).entrySet()) {
            // 已删除的文档绝不能被重新加载进快照索引（重建/修复都不能让它复活）。
            DocumentRecord doc = catalog.findDocument(e.getKey(), false).orElse(null);
            if (doc == null) {
                continue;
            }
            List<Chunk> chunks = content.findChunksByRevision(e.getValue());
            Set<String> parentIds = new HashSet<>();
            for (Chunk c : chunks) {
                if (c.parentChunkId() != null) {
                    parentIds.add(c.parentChunkId());
                }
            }
            for (Chunk c : chunks) {
                if (parentIds.contains(c.id())) {
                    continue;
                }
                float[] vec = content.findEmbedding(c.id()).orElse(null);
                if (vec == null || vec.length == 0) {
                    continue;
                }
                entries.add(new IndexEntry(c, vec, doc.tags() == null ? List.of() : doc.tags(), doc.updatedAt()));
            }
        }
        entries.sort(Comparator.comparing(a -> a.chunk().id()));
        return entries;
    }

    public Integer snapshotVectorDimensions(String kbId, String snapshotId) {
        return vectorIndex.embeddingDimensions(kbId, snapshotId);
    }

    /** 快照还没有向量表，或向量维度与配置的 embedding 模型一致时返回 true。 */
    public boolean vectorDimensionsCompatible(String kbId, String snapshotId) {
        Integer dims = vectorIndex.embeddingDimensions(kbId, snapshotId);
        int configured = props.model("embedding").getDimensions();
        return dims == null || configured <= 0 || dims == configured;
    }

    public int buildVectorIndex(String kbId, String snapshotId) {
        requireNotPurged(snapshotId);
        long start = System.nanoTime();
        List<IndexEntry> entries = loadEntries(kbId, snapshotId);
        int dims = props.model("embedding").getDimensions();
        try {
            vectorIndex.createSnapshotIndex(kbId, snapshotId, entries, dims);
        } catch (RuntimeException e) {
            metrics.increment(MetricsService.FAILED_UPDATES, "store", "vector");
            metrics.increment(MetricsService.INDEX_WRITE_ATTEMPTS, "store", "vector");
            metrics.recordIndexWrite(false);
            throw e;
        }
        String checksum = checksum(entries);
        builds.insertArtifact(snapshotId, "VECTOR_INDEX", "pgvector:" + kbId + "_" + snapshotId, checksum, "VERIFIED");
        metrics.increment(MetricsService.INDEX_WRITE_ATTEMPTS, "store", "vector");
        metrics.increment(MetricsService.INDEX_WRITE_SUCCESS, "store", "vector");
        metrics.recordIndexWrite(true);
        metrics.recordStage("index_vector", java.time.Duration.ofNanos(System.nanoTime() - start));
        // document.index_* / active_revision_id 只在发布时切换（DeploymentService）。
        return entries.size();
    }

    public int buildLexicalIndex(String kbId, String snapshotId) {
        requireNotPurged(snapshotId);
        List<IndexEntry> entries = loadEntries(kbId, snapshotId);
        metrics.increment(MetricsService.INDEX_WRITE_ATTEMPTS, "store", "lexical");
        try {
            lexicalIndex.createSnapshotIndex(kbId, snapshotId, entries);
        } catch (RuntimeException e) {
            metrics.increment(MetricsService.FAILED_UPDATES, "store", "lexical");
            metrics.increment(MetricsService.INDEX_WRITE_ATTEMPTS, "store", "lexical");
            metrics.recordIndexWrite(false);
            throw e;
        }
        builds.insertArtifact(snapshotId, "LEXICAL_INDEX", "elasticsearch:" + kbId + "_" + snapshotId, checksum(entries), "VERIFIED");
        metrics.increment(MetricsService.INDEX_WRITE_SUCCESS, "store", "lexical");
        metrics.recordIndexWrite(true);
        return entries.size();
    }

    private void requireNotPurged(String snapshotId) {
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "快照不存在"));
        if (isPurged(snapshot)) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "已清理的快照不可重建索引");
        }
    }

    private List<IndexEntry> entriesForDocument(DocumentRecord doc, String revId) {
        List<IndexEntry> entries = new ArrayList<>();
        List<Chunk> chunks = content.findChunksByRevision(revId);
        Set<String> parentIds = new HashSet<>();
        for (Chunk c : chunks) {
            if (c.parentChunkId() != null) {
                parentIds.add(c.parentChunkId());
            }
        }
        for (Chunk c : chunks) {
            if (parentIds.contains(c.id())) {
                continue;
            }
            float[] vec = content.findEmbedding(c.id()).orElse(null);
            if (vec == null || vec.length == 0) {
                continue;
            }
            entries.add(new IndexEntry(c, vec, doc.tags() == null ? List.of() : doc.tags(), doc.updatedAt()));
        }
        return entries;
    }

    /**
     * I-08 定向修复：在不清掉快照索引的前提下，对账并修复某个快照里的单个文档，
     * 这样在线快照上的修复不会让活跃索引下线。已删除的文档只做删除。
     */
    public int repairDocument(String kbId, String snapshotId, String documentId) {
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "快照不存在"));
        if (isPurged(snapshot)) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "已清理的快照不可修复索引");
        }
        if (!vectorIndex.indexExists(kbId, snapshotId)) {
            buildVectorIndex(kbId, snapshotId);
        }
        if (!lexicalIndex.indexExists(kbId, snapshotId)) {
            try {
                buildLexicalIndex(kbId, snapshotId);
            } catch (RuntimeException e) {
                log.warn("lexical rebuild failed kb={} snapshot={} error={}", kbId, snapshotId, e.getMessage());
            }
        }
        DocumentRecord doc = catalog.findDocument(documentId, false).orElse(null);
        String revId = targetRevisions(snapshot).get(documentId);
        List<IndexEntry> entries = (doc == null || revId == null) ? List.of() : entriesForDocument(doc, revId);
        Integer targetDims = vectorIndex.embeddingDimensions(kbId, snapshotId);
        if (!entries.isEmpty() && !vectorsMatch(targetDims, entries)) {
            log.warn("skip vector repair due to dimension mismatch kb={} snapshot={} document={} targetDims={} entryDims={}",
                    kbId, snapshotId, documentId, targetDims, entries.get(0).embedding().length);
            return 0;
        }
        vectorIndex.deleteByDocument(kbId, snapshotId, documentId);
        lexicalIndex.deleteByDocument(kbId, snapshotId, documentId);
        if (!entries.isEmpty()) {
            vectorIndex.upsertEntries(kbId, snapshotId, entries);
            lexicalIndex.indexEntries(kbId, snapshotId, entries);
        }
        return entries.size();
    }

    /** 就地对账并修复快照里的所有文档（不删除快照索引）。 */
    public void repairSnapshot(String kbId, String snapshotId) {
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "快照不存在"));
        if (isPurged(snapshot)) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "已清理的快照不可修复索引");
        }
        if (!vectorIndex.indexExists(kbId, snapshotId)) {
            buildVectorIndex(kbId, snapshotId);
        }
        if (!lexicalIndex.indexExists(kbId, snapshotId)) {
            try {
                buildLexicalIndex(kbId, snapshotId);
            } catch (RuntimeException e) {
                log.warn("lexical rebuild failed kb={} snapshot={} error={}", kbId, snapshotId, e.getMessage());
            }
        }
        Integer targetDims = vectorIndex.embeddingDimensions(kbId, snapshotId);
        for (String docId : targetRevisions(snapshot).keySet()) {
            DocumentRecord doc = catalog.findDocument(docId, false).orElse(null);
            String revId = targetRevisions(snapshot).get(docId);
            List<IndexEntry> entries = (doc == null || revId == null) ? List.of() : entriesForDocument(doc, revId);
            if (!entries.isEmpty() && !vectorsMatch(targetDims, entries)) {
                log.warn("skip vector repair due to dimension mismatch kb={} snapshot={} document={} targetDims={} entryDims={}",
                        kbId, snapshotId, docId, targetDims, entries.get(0).embedding().length);
                continue;
            }
            vectorIndex.deleteByDocument(kbId, snapshotId, docId);
            lexicalIndex.deleteByDocument(kbId, snapshotId, docId);
            if (!entries.isEmpty()) {
                vectorIndex.upsertEntries(kbId, snapshotId, entries);
                lexicalIndex.indexEntries(kbId, snapshotId, entries);
            }
        }
    }

    private static boolean isPurged(Snapshot snapshot) {
        return "PURGED".equals(snapshot.status())
                || (snapshot.metrics() != null && Boolean.TRUE.equals(snapshot.metrics().get("purged")));
    }

    private static boolean vectorsMatch(Integer targetDims, List<IndexEntry> entries) {
        if (targetDims == null) {
            return true;
        }
        for (IndexEntry e : entries) {
            if (e.embedding() == null || e.embedding().length != targetDims) {
                return false;
            }
        }
        return true;
    }

    public void rebuildAll(String kbId, String snapshotId) {
        requireNotPurged(snapshotId);
        vectorIndex.dropSnapshotIndex(kbId, snapshotId);
        lexicalIndex.dropSnapshotIndex(kbId, snapshotId);
        buildVectorIndex(kbId, snapshotId);
        try {
            buildLexicalIndex(kbId, snapshotId);
        } catch (RuntimeException e) {
            log.warn("lexical rebuild failed kb={} snapshot={} error={}", kbId, snapshotId, e.getMessage());
        }
    }

    public static String checksum(List<IndexEntry> entries) {
        StringBuilder sb = new StringBuilder();
        for (IndexEntry e : entries) {
            sb.append(e.chunk().id()).append(':').append(Hashing.md5Hex(e.chunk().content() == null ? "" : e.chunk().content())).append(',');
        }
        return Hashing.md5Hex(sb.toString());
    }

    public Map<String, Object> snapshotInfo(String kbId, String snapshotId) {
        Map<String, Object> m = new HashMap<>();
        m.put("vectorExists", vectorIndex.indexExists(kbId, snapshotId));
        m.put("lexicalExists", lexicalIndex.indexExists(kbId, snapshotId));
        return m;
    }
}
