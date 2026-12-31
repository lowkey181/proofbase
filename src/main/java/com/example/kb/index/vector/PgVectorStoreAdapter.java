package com.example.kb.index.vector;

import com.example.kb.common.Ids;
import com.example.kb.common.Json;
import com.example.kb.domain.AclEntry;
import com.example.kb.domain.Chunk;
import com.example.kb.index.IndexEntry;
import com.example.kb.repository.Db;
import com.example.kb.repository.ReleaseRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.stereotype.Component;

/**
 * 基于 pgvector 的 Spring AI VectorStore 适配器。系统其余部分面向领域层的 VectorIndex
 * （带 ACL、每次构建一张快照表），这个适配器对外暴露标准 VectorStore 契约，
 * 以便把向量后端换成 Qdrant 或其他 Spring AI VectorStore 实现。
 */
@Component
public class PgVectorStoreAdapter implements VectorStore {

    private static final Map<String, String> COLUMN_MAP = Map.of(
            "kbId", "kb_id",
            "documentId", "document_id",
            "revisionId", "revision_id",
            "strategyVersion", "strategy_version",
            "embeddingVersion", "embedding_version",
            "parentChunkId", "parent_chunk_id");

    private final Db db;
    private final EmbeddingModel embeddingModel;
    private final PgVectorIndex vectorIndex;
    private final ReleaseRepository release;

    public PgVectorStoreAdapter(Db db, EmbeddingModel embeddingModel, PgVectorIndex vectorIndex, ReleaseRepository release) {
        this.db = db;
        this.embeddingModel = embeddingModel;
        this.vectorIndex = vectorIndex;
        this.release = release;
    }

    @Override
    public String getName() {
        return "pgVectorStore";
    }

    @Override
    public void add(List<Document> documents) {
        if (documents == null || documents.isEmpty()) {
            return;
        }
        List<String> texts = documents.stream().map(Document::getText).toList();
        List<float[]> vectors = embeddingModel.embed(texts);
        Map<String, List<IndexEntry>> bySnapshot = new LinkedHashMap<>();
        for (int i = 0; i < documents.size(); i++) {
            Document d = documents.get(i);
            Map<String, Object> md = d.getMetadata();
            String kbId = String.valueOf(md.getOrDefault("kbId", ""));
            String snapshotId = md.get("snapshotId") != null ? String.valueOf(md.get("snapshotId")) : vectorIndex.resolveActiveSnapshot(kbId);
            if (kbId.isBlank() || snapshotId == null || !Ids.isSafeId(kbId) || !Ids.isSafeId(snapshotId)) {
                throw new IllegalArgumentException("kbId and snapshotId (or an active alias) are required for pgVectorStore.add");
            }
            List<AclEntry> acl = md.get("acl") != null ? Json.toList(Json.toJson(md.get("acl")), AclEntry.class) : List.of();
            List<String> tags = md.get("tags") instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of();
            Instant updatedAt = md.get("updatedAt") != null ? Instant.parse(String.valueOf(md.get("updatedAt"))) : Instant.now();
            Chunk chunk = new Chunk(d.getId(), str(md.get("revisionId")), str(md.get("documentId")), kbId,
                    md.get("ordinal") instanceof Number n ? n.intValue() : i, d.getText(),
                    md.get("tokenCount") instanceof Number n ? n.intValue() : 0, null,
                    md.get("embeddingVersion") == null ? null : String.valueOf(md.get("embeddingVersion")),
                    md.get("strategyName") == null ? "FIXED_WINDOW" : String.valueOf(md.get("strategyName")),
                    str(md.get("strategyVersion")), str(md.get("sectionPath")),
                    md.get("pageNo") instanceof Number n ? n.intValue() : null, str(md.get("parentChunkId")),
                    acl, str(md.get("sourceUri")), md.get("docVersion") instanceof Number n ? n.intValue() : null, updatedAt);
            bySnapshot.computeIfAbsent(kbId + "|" + snapshotId, k -> new ArrayList<>())
                    .add(new IndexEntry(chunk, vectors.get(i), tags, updatedAt));
        }
        for (Map.Entry<String, List<IndexEntry>> e : bySnapshot.entrySet()) {
            String[] parts = e.getKey().split("\\|");
            vectorIndex.upsertEntries(parts[0], parts[1], e.getValue());
        }
    }

    @Override
    public void delete(List<String> idList) {
        if (idList == null || idList.isEmpty()) {
            return;
        }
        for (String table : snapshotTables()) {
            for (String id : idList) {
                db.update("DELETE FROM " + PgVectorIndex.quote(table) + " WHERE chunk_id = ?", id);
            }
        }
    }

    @Override
    public void delete(Filter.Expression filterExpression) {
        Where where = translate(filterExpression);
        for (String table : snapshotTables()) {
            List<Object> params = new ArrayList<>(where.params);
            db.update("DELETE FROM " + PgVectorIndex.quote(table) + " WHERE " + where.sql, params.toArray());
        }
    }

    @Override
    public List<Document> similaritySearch(SearchRequest request) {
        if (request.getFilterExpression() == null) {
            throw new IllegalArgumentException("kbId filter is required for pgVectorStore.similaritySearch");
        }
        Where where = translate(request.getFilterExpression());
        String kbId = where.kbId;
        String snapshotId = vectorIndex.resolveActiveSnapshot(kbId);
        if (snapshotId == null) {
            return List.of();
        }
        String table = PgVectorIndex.tableName(kbId, snapshotId);
        float[] vector = embeddingModel.embed(request.getQuery());
        List<Object> params = new ArrayList<>();
        String vec = com.example.kb.repository.ContentRepository.vectorLiteral(vector);
        StringBuilder sql = new StringBuilder("SELECT chunk_id, document_id, revision_id, content, section_path, page_no, parent_chunk_id, strategy_version, embedding_version, ordinal, acl::text AS acl, 1 - (embedding <=> CAST(? AS vector)) AS score FROM " + PgVectorIndex.quote(table) + " WHERE ");
        params.add(vec);
        sql.append(where.sql);
        sql.append(" ORDER BY embedding <=> CAST(? AS vector) LIMIT ?");
        params.add(vec);
        params.add(Math.max(1, request.getTopK()));
        List<Document> docs = new ArrayList<>();
        for (Map<String, Object> row : db.rows(sql.toString(), params.toArray())) {
            Map<String, Object> md = new LinkedHashMap<>();
            md.put("kbId", kbId);
            md.put("chunkId", row.get("chunk_id"));
            md.put("documentId", row.get("document_id"));
            md.put("revisionId", row.get("revision_id"));
            md.put("sectionPath", row.get("section_path"));
            md.put("pageNo", row.get("page_no"));
            md.put("parentChunkId", row.get("parent_chunk_id"));
            md.put("strategyVersion", row.get("strategy_version"));
            md.put("embeddingVersion", row.get("embedding_version"));
            md.put("ordinal", row.get("ordinal"));
            md.put("acl", Json.toList(String.valueOf(row.get("acl")), AclEntry.class));
            double score = ((Number) row.get("score")).doubleValue();
            if (score < request.getSimilarityThreshold()) {
                continue;
            }
            docs.add(Document.builder().id(String.valueOf(row.get("chunk_id"))).text(String.valueOf(row.get("content")))
                    .metadata(md).score(score).build());
        }
        return docs;
    }

    private List<String> snapshotTables() {
        return db.jdbc().sql("SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' AND table_name ~ '^[0-9a-f]{32}_[0-9a-f]{30,32}$'")
                .query(String.class).list();
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private record Where(String sql, List<Object> params, String kbId) {
    }

    private Where translate(Filter.Expression expr) {
        List<Object> params = new ArrayList<>();
        String[] kb = {null};
        String sql = translateNode(expr, params, kb);
        if (kb[0] == null) {
            throw new IllegalArgumentException("kbId filter is required");
        }
        return new Where(sql, params, kb[0]);
    }

    private String translateNode(Filter.Operand op, List<Object> params, String[] kb) {
        if (op instanceof Filter.Group g) {
            return translateNode(g.content(), params, kb);
        }
        if (!(op instanceof Filter.Expression e)) {
            throw new IllegalArgumentException("unsupported filter operand");
        }
        Filter.ExpressionType type = e.type();
        if (type == Filter.ExpressionType.AND || type == Filter.ExpressionType.OR) {
            String left = translateNode(e.left(), params, kb);
            String right = translateNode(e.right(), params, kb);
            return "(" + left + (type == Filter.ExpressionType.AND ? " AND " : " OR ") + right + ")";
        }
        if (type == Filter.ExpressionType.EQ && e.left() instanceof Filter.Key key && e.right() instanceof Filter.Value val) {
            Object v = val.value();
            if (v instanceof List<?> || v instanceof Map<?, ?> || v == null) {
                throw new IllegalArgumentException("filter value must be scalar");
            }
            if ("kbId".equals(key.key())) {
                kb[0] = String.valueOf(v);
            }
            if ("aclPrincipal".equals(key.key())) {
                params.add(String.valueOf(v));
                return "? = ANY(acl_principals)";
            }
            String column = COLUMN_MAP.get(key.key());
            if (column == null) {
                throw new IllegalArgumentException("unsupported filter key: " + key.key());
            }
            params.add(v);
            return column + " = ?";
        }
        throw new IllegalArgumentException("unsupported filter expression: " + type);
    }
}
