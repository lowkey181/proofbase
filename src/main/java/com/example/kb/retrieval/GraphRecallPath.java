package com.example.kb.retrieval;

import com.example.kb.common.Actor;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.Kb;
import com.example.kb.domain.Snapshot;
import com.example.kb.graph.GraphQueryService;
import com.example.kb.index.SnapshotIndexer;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.security.AclService;
import com.example.kb.security.FilterValueCoercer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * R-03 图谱召回路径：从查询链接到实体 -> N 跳扩展 -> 源分块。扩展范围限定在
 * 被路由的快照内（灰度/回滚可感知），并强制当前文档 ACL 和所有支持的过滤条件。
 */
@Component
public class GraphRecallPath {

    private final GraphQueryService graphQuery;
    private final ContentRepository content;
    private final CatalogRepository catalog;
    private final AclService aclService;
    private final BuildRepository builds;
    private final SnapshotIndexer snapshotIndexer;
    private final KbProperties props;

    public GraphRecallPath(GraphQueryService graphQuery, ContentRepository content, CatalogRepository catalog,
                           AclService aclService, BuildRepository builds, SnapshotIndexer snapshotIndexer,
                           KbProperties props) {
        this.graphQuery = graphQuery;
        this.content = content;
        this.catalog = catalog;
        this.aclService = aclService;
        this.builds = builds;
        this.snapshotIndexer = snapshotIndexer;
        this.props = props;
    }

    public List<Candidate> recall(String kbId, String query, List<String> principalKeys, Map<String, Object> filters, int topK) {
        return recall(kbId, null, query, null, principalKeys, filters, topK);
    }

    public List<Candidate> recall(String kbId, String snapshotId, String query, Actor actor,
                                  List<String> principalKeys, Map<String, Object> filters, int topK) {
        int hops = Math.max(1, Math.min(props.getRetrieval().getGraphExpandHops(), props.getGraph().getMaxHops()));
        List<String> chunkIds = graphQuery.relatedChunkIds(kbId, snapshotId, query, hops, topK);
        if (chunkIds.isEmpty()) {
            return List.of();
        }
        Snapshot snapshot = snapshotId == null ? null : builds.findSnapshot(snapshotId).orElse(null);
        Map<String, String> targetRevisions = snapshot == null ? Map.of() : snapshotIndexer.targetRevisions(snapshot);
        Kb kb = catalog.findKb(kbId).orElse(null);
        if (kb == null) {
            return List.of();
        }
        Map<String, Chunk> byId = new HashMap<>();
        for (Chunk c : content.findChunksByIds(chunkIds)) {
            byId.put(c.id(), c);
        }
        Map<String, DocumentRecord> docs = new HashMap<>();
        List<Candidate> out = new ArrayList<>();
        int rank = 0;
        for (String id : chunkIds) {
            Chunk c = byId.get(id);
            if (c == null || !kbId.equals(c.kbId())) {
                continue;
            }
            DocumentRecord doc = docs.computeIfAbsent(c.documentId(), did -> catalog.findDocument(did, false).orElse(null));
            if (doc == null || !kbId.equals(doc.kbId())) {
                continue;
            }
            if (!targetRevisions.isEmpty()) {
                String expectedRev = targetRevisions.get(doc.id());
                if (expectedRev == null || !expectedRev.equals(c.revisionId())) {
                    continue;
                }
            } else if (doc.activeRevisionId() != null && !doc.activeRevisionId().equals(c.revisionId())) {
                continue;
            }
            if (actor != null && !aclService.canRead(kb, doc, actor)) {
                continue;
            }
            if (actor == null && !legacyAllowed(c, principalKeys)) {
                continue;
            }
            if (!FilterValueCoercer.matches(doc, c, filters)) {
                continue;
            }
            rank++;
            out.add(new Candidate(c.id(), c.documentId(), c.revisionId(), c.kbId(), c.content(), c.sectionPath(),
                    c.pageNo(), c.parentChunkId(), c.strategyVersion(), c.embeddingVersion(), c.ordinal(), "graph",
                    1.0 / rank, rank, 0.0, null, null, false, doc.title()));
        }
        return out;
    }

    private boolean legacyAllowed(Chunk c, List<String> principalKeys) {
        if (principalKeys == null || principalKeys.isEmpty() || c.acl() == null) {
            return false;
        }
        return c.acl().stream().anyMatch(e -> principalKeys.contains(e.principalKey()));
    }
}
