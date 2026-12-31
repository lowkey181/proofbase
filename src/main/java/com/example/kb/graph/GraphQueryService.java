package com.example.kb.graph;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.Deployment;
import com.example.kb.domain.EntityRecord;
import com.example.kb.domain.RelationRecord;
import com.example.kb.domain.Snapshot;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.GraphRepository;
import com.example.kb.repository.ReleaseRepository;
import com.example.kb.security.AclService;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;

/** K-06 图谱查询：邻居、N 跳扩展（跳数受 kb.graph.max-hops 限制）、路径搜索。 */
@Service
public class GraphQueryService {

    private final GraphRepository graphRepo;
    private final AclService aclService;
    private final KbProperties props;
    private final ContentRepository content;
    private final ReleaseRepository release;
    private final BuildRepository builds;

    public GraphQueryService(GraphRepository graphRepo, AclService aclService, KbProperties props,
                             ContentRepository content, ReleaseRepository release, BuildRepository builds) {
        this.graphRepo = graphRepo;
        this.aclService = aclService;
        this.props = props;
        this.content = content;
        this.release = release;
        this.builds = builds;
    }

    /** 图谱读取用的有效快照：当前 ACTIVE 的发布，没有则退到最新的有效快照。 */
    public String effectiveSnapshotId(String kbId) {
        Optional<Deployment> active = release.currentActive(kbId);
        if (active.isPresent()) {
            return active.get().snapshotId();
        }
        return builds.latestValidSnapshot(kbId).map(Snapshot::id).orElse(null);
    }

    /** 有效快照的关系里引用到的实体（把过期/孤立实体挡在图谱之外）。 */
    public List<EntityRecord> activeEntities(String kbId) {
        return activeEntities(kbId, effectiveSnapshotId(kbId));
    }

    public List<EntityRecord> activeEntities(String kbId, String snapshotId) {
        if (snapshotId == null) {
            return List.of();
        }
        Set<String> ids = new LinkedHashSet<>();
        for (RelationRecord r : graphRepo.listEffectiveRelationsByKb(kbId, snapshotId)) {
            ids.add(r.sourceId());
            ids.add(r.targetId());
        }
        List<EntityRecord> out = new ArrayList<>();
        for (String id : ids) {
            graphRepo.findEntity(id).ifPresent(out::add);
        }
        return out;
    }

    public List<EntityRecord> listEntities(String kbId, Actor actor) {
        aclService.requireReadKb(kbId, actor);
        return activeEntities(kbId);
    }

    public com.example.kb.common.PageResult<Map<String, Object>> listRelations(String kbId,
                                                                              com.example.kb.common.PageQuery page,
                                                                              Actor actor) {
        return listRelations(kbId, page, null, null, null, actor);
    }

    public com.example.kb.common.PageResult<Map<String, Object>> listRelations(String kbId,
                                                                              com.example.kb.common.PageQuery page,
                                                                              String q, String type, String reviewStatus,
                                                                              Actor actor) {
        aclService.requireReadKb(kbId, actor);
        String snapshotId = effectiveSnapshotId(kbId);
        if (snapshotId == null) {
            return com.example.kb.common.PageResult.of(List.of(), page, 0);
        }
        List<Map<String, Object>> rows = graphRepo.pageRelationsByKb(kbId, snapshotId, q, type, reviewStatus, page.size(), page.offset());
        long total = graphRepo.countRelationsByKb(kbId, snapshotId, q, type, reviewStatus);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", row.get("id"));
            m.put("kbId", row.get("kb_id"));
            m.put("sourceId", row.get("source_id"));
            m.put("targetId", row.get("target_id"));
            m.put("sourceName", row.get("source_name"));
            m.put("targetName", row.get("target_name"));
            m.put("type", row.get("type"));
            m.put("direction", row.get("direction"));
            m.put("sourceChunkId", row.get("source_chunk_id"));
            m.put("confidence", row.get("confidence"));
            m.put("reviewStatus", row.get("review_status"));
            m.put("extractionChannel", row.get("extraction_channel"));
            m.put("snapshotId", row.get("snapshot_id"));
            m.put("createdAt", row.get("created_at"));
            m.put("updatedAt", row.get("updated_at"));
            items.add(m);
        }
        return com.example.kb.common.PageResult.of(items, page, total);
    }

    /**
     * 初始图谱视图：实体 + 已通过的关系（做了数量上限，保证规模大时画布也能用）。
     * 实体按已通过关系的度数排序，优先包含连接最多的节点。
     */
    public Map<String, Object> overview(String kbId, Integer maxNodes, Integer maxEdges, Actor actor) {
        aclService.requireReadKb(kbId, actor);
        int nodeLimit = maxNodes == null || maxNodes <= 0 ? 300 : Math.min(maxNodes, 1000);
        int edgeLimit = maxEdges == null || maxEdges <= 0 ? 800 : Math.min(maxEdges, 5000);
        String snapshotId = effectiveSnapshotId(kbId);
        List<EntityRecord> allEntities = snapshotId == null ? List.of() : activeEntities(kbId);
        List<RelationRecord> effective = snapshotId == null ? List.of() : graphRepo.listEffectiveRelationsByKb(kbId, snapshotId);
        Map<String, Integer> degree = new HashMap<>();
        for (RelationRecord r : effective) {
            degree.merge(r.sourceId(), 1, Integer::sum);
            degree.merge(r.targetId(), 1, Integer::sum);
        }
        List<EntityRecord> ordered = new ArrayList<>(allEntities);
        ordered.sort((a, b) -> {
            int cmp = Integer.compare(degree.getOrDefault(b.id(), 0), degree.getOrDefault(a.id(), 0));
            return cmp != 0 ? cmp : a.canonicalName().compareToIgnoreCase(b.canonicalName());
        });
        List<EntityRecord> chosen = ordered.subList(0, Math.min(nodeLimit, ordered.size()));
        Map<String, Boolean> included = new HashMap<>();
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (EntityRecord e : chosen) {
            included.put(e.id(), true);
            Map<String, Object> view = entityView(e);
            view.put("degree", degree.getOrDefault(e.id(), 0));
            nodes.add(view);
        }
        List<Map<String, Object>> edges = new ArrayList<>();
        for (RelationRecord r : effective) {
            if (edges.size() >= edgeLimit) {
                break;
            }
            if (!included.containsKey(r.sourceId()) || !included.containsKey(r.targetId())) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.id());
            m.put("relationId", r.id());
            m.put("sourceId", r.sourceId());
            m.put("targetId", r.targetId());
            m.put("type", r.type());
            m.put("direction", r.direction());
            m.put("confidence", r.confidence());
            m.put("reviewStatus", r.reviewStatus());
            m.put("sourceChunkId", r.sourceChunkId());
            edges.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kbId", kbId);
        out.put("totalEntities", allEntities.size());
        out.put("totalRelations", effective.size());
        out.put("truncated", chosen.size() < allEntities.size() || edges.size() < effective.size());
        out.put("nodes", nodes);
        out.put("edges", edges);
        return out;
    }

    /** 某知识库的实体合并记录（供回滚界面使用）。 */
    public List<Map<String, Object>> listMerges(String kbId, Actor actor) {
        aclService.requireReadKb(kbId, actor);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : graphRepo.listMerges(kbId)) {
            Map<String, Object> view = new LinkedHashMap<>(m);
            if (m.get("source_entity_id") != null) {
                graphRepo.findEntity(String.valueOf(m.get("source_entity_id")))
                        .ifPresent(e -> view.put("sourceName", e.canonicalName()));
            }
            if (m.get("target_entity_id") != null) {
                graphRepo.findEntity(String.valueOf(m.get("target_entity_id")))
                        .ifPresent(e -> view.put("targetName", e.canonicalName()));
            }
            out.add(view);
        }
        return out;
    }

    public Map<String, Object> relationDetail(String relationId, Actor actor) {
        RelationRecord r = graphRepo.findRelation(relationId)
                .orElseThrow(() -> new KbException(com.example.kb.common.ErrorCode.RESOURCE_NOT_FOUND, "关系不存在"));
        aclService.requireReadKb(r.kbId(), actor);
        Map<String, Object> out = relationSummary(r);
        graphRepo.findEntity(r.sourceId()).ifPresent(e -> out.put("sourceEntity", entityView(e)));
        graphRepo.findEntity(r.targetId()).ifPresent(e -> out.put("targetEntity", entityView(e)));
        content.findChunk(r.sourceChunkId()).ifPresent(c -> {
            Map<String, Object> chunk = new LinkedHashMap<>();
            chunk.put("id", c.id());
            chunk.put("documentId", c.documentId());
            chunk.put("sectionPath", c.sectionPath());
            chunk.put("pageNo", c.pageNo());
            chunk.put("content", c.content());
            out.put("sourceChunk", chunk);
        });
        return out;
    }

    private Map<String, Object> relationSummary(RelationRecord r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.id());
        m.put("kbId", r.kbId());
        m.put("sourceId", r.sourceId());
        m.put("targetId", r.targetId());
        m.put("sourceName", graphRepo.findEntity(r.sourceId()).map(EntityRecord::canonicalName).orElse(null));
        m.put("targetName", graphRepo.findEntity(r.targetId()).map(EntityRecord::canonicalName).orElse(null));
        m.put("type", r.type());
        m.put("direction", r.direction());
        m.put("sourceChunkId", r.sourceChunkId());
        m.put("confidence", r.confidence());
        m.put("reviewStatus", r.reviewStatus());
        m.put("extractionChannel", r.extractionChannel());
        m.put("snapshotId", r.snapshotId());
        m.put("createdAt", r.createdAt());
        m.put("updatedAt", r.updatedAt());
        return m;
    }

    public Map<String, Object> neighbors(String kbId, String entityId, Actor actor) {
        aclService.requireReadKb(kbId, actor);
        EntityRecord entity = requireEntity(kbId, entityId);
        List<Map<String, Object>> relations = new ArrayList<>();
        String snapshotId = effectiveSnapshotId(kbId);
        if (snapshotId != null) {
            for (RelationRecord r : graphRepo.listRelationsTouchingEntity(entityId, snapshotId)) {
                if (!r.kbId().equals(kbId)) {
                    continue;
                }
                relations.add(relationView(r, entityId));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("entity", entityView(entity));
        out.put("neighbors", relations);
        return out;
    }

    public Map<String, Object> expand(String kbId, String entityId, int hops, Actor actor) {
        aclService.requireReadKb(kbId, actor);
        requireEntity(kbId, entityId);
        int max = props.getGraph().getMaxHops();
        if (hops < 1 || hops > max) {
            throw new KbException(ErrorCode.GRAPH_HOPS_EXCEEDED, "跳数 " + hops + " 超过上限 " + max);
        }
        Map<String, Object> out = bfs(kbId, entityId, hops);
        out.put("maxHops", max);
        return out;
    }

    public Map<String, Object> path(String kbId, String fromId, String toId, Actor actor) {
        aclService.requireReadKb(kbId, actor);
        requireEntity(kbId, fromId);
        requireEntity(kbId, toId);
        String snapshotId = effectiveSnapshotId(kbId);
        List<RelationRecord> relations = snapshotId == null ? List.of() : graphRepo.listEffectiveRelationsByKb(kbId, snapshotId);
        Map<String, List<RelationRecord>> adjacency = new HashMap<>();
        for (RelationRecord r : relations) {
            adjacency.computeIfAbsent(r.sourceId(), k -> new ArrayList<>()).add(r);
            adjacency.computeIfAbsent(r.targetId(), k -> new ArrayList<>()).add(r);
        }
        Map<String, String> parent = new HashMap<>();
        Map<String, RelationRecord> via = new HashMap<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(fromId);
        Set<String> visited = new HashSet<>();
        visited.add(fromId);
        boolean found = false;
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            if (cur.equals(toId)) {
                found = true;
                break;
            }
            for (RelationRecord r : adjacency.getOrDefault(cur, List.of())) {
                String next = r.sourceId().equals(cur) ? r.targetId() : r.sourceId();
                if (visited.add(next)) {
                    parent.put(next, cur);
                    via.put(next, r);
                    queue.add(next);
                }
            }
        }
        List<Map<String, Object>> edges = new ArrayList<>();
        List<String> nodeIds = new ArrayList<>();
        if (found) {
            List<String> reverseNodes = new ArrayList<>();
            String cur = toId;
            reverseNodes.add(cur);
            while (!cur.equals(fromId)) {
                RelationRecord r = via.get(cur);
                edges.add(0, relationView(r, parent.get(cur)));
                cur = parent.get(cur);
                reverseNodes.add(cur);
            }
            for (int i = reverseNodes.size() - 1; i >= 0; i--) {
                nodeIds.add(reverseNodes.get(i));
            }
        }
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (String id : nodeIds) {
            graphRepo.findEntity(id).ifPresent(e -> nodes.add(entityView(e)));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("found", found);
        out.put("nodes", nodes);
        out.put("edges", edges);
        return out;
    }

    /** 图谱召回用的实体链接：名字或别名出现在查询文本里的实体。 */
    public List<EntityRecord> linkEntities(String kbId, String query) {
        return linkEntities(kbId, query, effectiveSnapshotId(kbId));
    }

    public List<EntityRecord> linkEntities(String kbId, String query, String snapshotId) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        String normQuery = EntityService.normalize(query);
        List<EntityRecord> matched = new ArrayList<>();
        for (EntityRecord e : activeEntities(kbId, snapshotId)) {
            boolean hit = e.normalizedName().length() >= 2 && normQuery.contains(e.normalizedName());
            if (!hit && e.aliases() != null) {
                for (String alias : e.aliases()) {
                    String na = EntityService.normalize(alias);
                    if (na.length() >= 2 && normQuery.contains(na)) {
                        hit = true;
                        break;
                    }
                }
            }
            if (hit) {
                matched.add(e);
            }
        }
        return matched;
    }

    /** 返回从查询中提到的实体出发，在给定跳数内能到达的源分块 id。 */
    public List<String> relatedChunkIds(String kbId, String query, int hops, int limit) {
        return relatedChunkIds(kbId, effectiveSnapshotId(kbId), query, hops, limit);
    }

    public List<String> relatedChunkIds(String kbId, String snapshotId, String query, int hops, int limit) {
        int capped = Math.max(1, Math.min(hops, props.getGraph().getMaxHops()));
        LinkedHashMap<String, Double> weights = new LinkedHashMap<>();
        for (EntityRecord e : linkEntities(kbId, query, snapshotId)) {
            Map<String, Object> sub = bfs(kbId, snapshotId, e.id(), capped);
            Object edgesObj = sub.get("edges");
            if (edgesObj instanceof List<?> edges) {
                for (Object o : edges) {
                    if (o instanceof Map<?, ?> m) {
                        Object cid = m.get("sourceChunkId");
                        if (cid != null) {
                            double conf = m.get("confidence") instanceof Number n ? n.doubleValue() : 0.5;
                            weights.merge(String.valueOf(cid), conf, Math::max);
                        }
                    }
                }
            }
        }
        List<Map.Entry<String, Double>> list = new ArrayList<>(weights.entrySet());
        list.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Double> e : list) {
            if (out.size() >= limit) {
                break;
            }
            out.add(e.getKey());
        }
        return out;
    }

    private Map<String, Object> bfs(String kbId, String startId, int hops) {
        return bfs(kbId, effectiveSnapshotId(kbId), startId, hops);
    }

    private Map<String, Object> bfs(String kbId, String snapshotId, String startId, int hops) {
        List<RelationRecord> relations = snapshotId == null ? List.of() : graphRepo.listEffectiveRelationsByKb(kbId, snapshotId);
        Map<String, List<RelationRecord>> adjacency = new HashMap<>();
        for (RelationRecord r : relations) {
            adjacency.computeIfAbsent(r.sourceId(), k -> new ArrayList<>()).add(r);
            adjacency.computeIfAbsent(r.targetId(), k -> new ArrayList<>()).add(r);
        }
        Map<String, Integer> depth = new LinkedHashMap<>();
        depth.put(startId, 0);
        Deque<String> queue = new ArrayDeque<>();
        queue.add(startId);
        List<Map<String, Object>> edges = new ArrayList<>();
        Set<String> seenEdges = new HashSet<>();
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            int d = depth.get(cur);
            if (d >= hops) {
                continue;
            }
            for (RelationRecord r : adjacency.getOrDefault(cur, List.of())) {
                String next = r.sourceId().equals(cur) ? r.targetId() : r.sourceId();
                if (seenEdges.add(r.id())) {
                    edges.add(relationView(r, cur));
                }
                if (!depth.containsKey(next)) {
                    depth.put(next, d + 1);
                    queue.add(next);
                }
            }
        }
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (Map.Entry<String, Integer> e : depth.entrySet()) {
            Optional<EntityRecord> ent = graphRepo.findEntity(e.getKey());
            if (ent.isPresent()) {
                Map<String, Object> v = entityView(ent.get());
                v.put("depth", e.getValue());
                nodes.add(v);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("root", startId);
        out.put("hops", hops);
        out.put("nodes", nodes);
        out.put("edges", edges);
        return out;
    }

    private EntityRecord requireEntity(String kbId, String entityId) {
        EntityRecord e = graphRepo.findEntity(entityId).orElseThrow(() -> new KbException(ErrorCode.GRAPH_ENTITY_NOT_FOUND));
        if (!e.kbId().equals(kbId)) {
            throw new KbException(ErrorCode.GRAPH_ENTITY_NOT_FOUND);
        }
        return e;
    }

    private Map<String, Object> entityView(EntityRecord e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", e.id());
        m.put("canonicalName", e.canonicalName());
        String type = e.type();
        if (type == null || type.isBlank() || "UNKNOWN".equalsIgnoreCase(type)) {
            type = EntityService.inferType(e.canonicalName());
        }
        m.put("type", type);
        m.put("aliases", e.aliases());
        return m;
    }

    private Map<String, Object> relationView(RelationRecord r, String fromEntityId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("relationId", r.id());
        m.put("type", r.type());
        m.put("sourceId", r.sourceId());
        m.put("targetId", r.targetId());
        m.put("sourceChunkId", r.sourceChunkId());
        m.put("confidence", r.confidence());
        m.put("reviewStatus", r.reviewStatus());
        m.put("channel", r.extractionChannel());
        boolean outgoing = r.sourceId().equals(fromEntityId);
        m.put("direction", outgoing ? "OUTGOING" : "INCOMING");
        String otherId = outgoing ? r.targetId() : r.sourceId();
        graphRepo.findEntity(otherId).ifPresent(e -> m.put("neighbor", entityView(e)));
        return m;
    }
}
