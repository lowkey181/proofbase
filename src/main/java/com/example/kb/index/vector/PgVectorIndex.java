package com.example.kb.index.vector;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.Ids;
import com.example.kb.common.KbException;
import com.example.kb.domain.AclEntry;
import com.example.kb.index.IndexEntry;
import com.example.kb.index.SearchHit;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.Db;
import com.example.kb.repository.ReleaseRepository;
import com.example.kb.security.AclEvaluator;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 基于 pgvector 的 VectorIndex：每个快照表一个 HNSW 索引，ACL 和元数据过滤下推到 SQL，
 * 在召回前完成过滤（S-02 / I-04）。每个标识符都用 Ids.isSafeId 校验，每个值都走绑定参数。
 */
@Component
public class PgVectorIndex implements VectorIndex {

    private static final int DEFAULT_DIMENSIONS = 384;
    private final Db db;
    private final ReleaseRepository release;

    public PgVectorIndex(Db db, ReleaseRepository release) {
        this.db = db;
        this.release = release;
    }

    public static String tableName(String kbId, String snapshotId) {
        if (!Ids.isSafeId(kbId) || !Ids.isSafeId(snapshotId)) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "非法索引标识");
        }
        return kbId + "_" + snapshotId;
    }

    /** 给校验过的快照表标识符加引号，保证数字开头的名字也是合法 SQL。 */
    public static String quote(String ident) {
        return "\"" + ident + "\"";
    }

    public static String aliasName(String kbId) {
        if (!Ids.isSafeId(kbId)) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "非法知识空间标识");
        }
        return "kb_" + kbId + "_active";
    }

    @Override
    public void createSnapshotIndex(String kbId, String snapshotId, List<IndexEntry> entries, int dimensions) {
        String table = quote(tableName(kbId, snapshotId));
        int dims = dimensions > 0 ? dimensions : DEFAULT_DIMENSIONS;
        if (entries != null) {
            for (IndexEntry e : entries) {
                if (e.embedding() == null || e.embedding().length != dims) {
                    throw new IllegalStateException("切片向量维度与索引配置不一致: expected=" + dims
                            + " actual=" + (e.embedding() == null ? 0 : e.embedding().length));
                }
            }
        }
        db.update("DROP TABLE IF EXISTS " + table);
        db.update("CREATE TABLE " + table + " ("
                + "chunk_id VARCHAR(64) PRIMARY KEY, revision_id VARCHAR(64) NOT NULL, document_id VARCHAR(64) NOT NULL, "
                + "kb_id VARCHAR(64) NOT NULL, ordinal INT, content TEXT, embedding vector(" + dims + ") NOT NULL, "
                + "embedding_model VARCHAR(128), embedding_version VARCHAR(128), strategy_version VARCHAR(128), "
                + "section_path TEXT, page_no INT, parent_chunk_id VARCHAR(64), doc_version INT, "
                + "acl JSONB NOT NULL DEFAULT '[]'::jsonb, acl_principals TEXT[] NOT NULL DEFAULT '{}', "
                + "tags JSONB NOT NULL DEFAULT '[]'::jsonb, updated_at TIMESTAMPTZ)");
        db.update("CREATE INDEX ON " + table + " USING hnsw (embedding vector_cosine_ops)");
        db.update("CREATE INDEX ON " + table + " (document_id)");
        db.update("CREATE INDEX ON " + table + " (acl_principals)");
        upsertEntries(kbId, snapshotId, entries);
    }

    @Override
    public void upsertEntries(String kbId, String snapshotId, List<IndexEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return;
        }
        String table = quote(tableName(kbId, snapshotId));
        for (IndexEntry e : entries) {
            var c = e.chunk();
            List<String> principals = new ArrayList<>();
            if (c.acl() != null) {
                for (AclEntry a : c.acl()) {
                    principals.add(a.principalKey());
                }
            }
            String vector = ContentRepository.vectorLiteral(e.embedding());
            db.update("INSERT INTO " + table + " (chunk_id, revision_id, document_id, kb_id, ordinal, content, embedding, embedding_model, embedding_version, strategy_version, section_path, page_no, parent_chunk_id, doc_version, acl, acl_principals, tags, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, CAST(? AS vector), ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS text[]), CAST(? AS jsonb), ?) "
                            + "ON CONFLICT (chunk_id) DO UPDATE SET content = EXCLUDED.content, embedding = EXCLUDED.embedding, embedding_model = EXCLUDED.embedding_model, embedding_version = EXCLUDED.embedding_version, strategy_version = EXCLUDED.strategy_version, section_path = EXCLUDED.section_path, page_no = EXCLUDED.page_no, parent_chunk_id = EXCLUDED.parent_chunk_id, doc_version = EXCLUDED.doc_version, acl = EXCLUDED.acl, acl_principals = EXCLUDED.acl_principals, tags = EXCLUDED.tags, updated_at = EXCLUDED.updated_at",
                    c.id(), c.revisionId(), c.documentId(), c.kbId(), c.ordinal(), c.content(), vector,
                    c.embeddingModel(), c.embeddingVersion(), c.strategyVersion(), c.sectionPath(), c.pageNo(),
                    c.parentChunkId(), c.docVersion(), com.example.kb.common.Json.toJson(c.acl()),
                    arrayLiteral(principals), com.example.kb.common.Json.toJson(e.tags() == null ? List.of() : e.tags()),
                    Timestamp.from(e.updatedAt() == null ? Instant.now() : e.updatedAt()));
        }
    }

    @Override
    public void deleteByDocument(String kbId, String snapshotId, String documentId) {
        String table = quote(tableName(kbId, snapshotId));
        if (tableExists(table)) {
            db.update("DELETE FROM " + table + " WHERE document_id = ?", documentId);
        }
    }

    @Override
    public int deleteByDocumentAllSnapshots(String kbId, String documentId) {
        if (!Ids.isSafeId(kbId)) {
            return 0;
        }
        int total = 0;
        List<String> tables = db.jdbc().sql("SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' AND table_name LIKE ?")
                .param(kbId + "_%").query(String.class).list();
        for (String t : tables) {
            if (!Ids.isSafeId(t)) {
                continue;
            }
            total += db.update("DELETE FROM " + quote(t) + " WHERE document_id = ?", documentId);
        }
        return total;
    }

    @Override
    public void updateAcl(String kbId, String snapshotId, String documentId, List<String> principalKeys, String aclJson) {
        String table = quote(tableName(kbId, snapshotId));
        if (!tableExists(table)) {
            return;
        }
        db.update("UPDATE " + table + " SET acl = CAST(? AS jsonb), acl_principals = CAST(? AS text[]) WHERE document_id = ?",
                aclJson == null ? "[]" : aclJson, arrayLiteral(principalKeys), documentId);
    }

    @Override
    public List<SearchHit> search(String kbId, float[] queryVector, List<String> principalKeys, Map<String, Object> filters, int topK) {
        String snapshotId = resolveActiveSnapshot(kbId);
        if (snapshotId == null) {
            return List.of();
        }
        return searchSnapshot(kbId, snapshotId, queryVector, principalKeys, filters, topK);
    }

    public List<SearchHit> searchSnapshot(String kbId, String snapshotId, float[] queryVector, List<String> principalKeys,
                                          Map<String, Object> filters, int topK) {
        String rawTable = tableName(kbId, snapshotId);
        String table = quote(rawTable);
        if (!tableExists(rawTable)) {
            return List.of();
        }
        Integer indexDims = dimensionsOf(rawTable);
        if (indexDims != null && queryVector != null && queryVector.length != indexDims) {
            throw new IllegalStateException("索引向量维度不匹配: index=" + indexDims + " query=" + queryVector.length
                    + "，请使用当前 embedding 配置重新构建并发布快照");
        }
        List<Object> params = new ArrayList<>();
        String vector = ContentRepository.vectorLiteral(queryVector);
        StringBuilder sql = new StringBuilder("SELECT chunk_id, document_id, revision_id, content, section_path, page_no, parent_chunk_id, strategy_version, embedding_version, ordinal, 1 - (embedding <=> CAST(? AS vector)) AS score FROM " + table + " WHERE ");
        params.add(vector);
        // ACL 过滤在打分和 limit 之前执行：未授权行不会进入候选集（H-03）
        if (principalKeys == null || principalKeys.isEmpty()) {
            sql.append("FALSE");
        } else {
            sql.append("acl_principals && CAST(? AS text[])");
            params.add(arrayLiteral(principalKeys));
        }
        appendFilters(sql, params, filters);
        sql.append(" ORDER BY embedding <=> CAST(? AS vector) LIMIT ?");
        params.add(vector);
        params.add(Math.max(1, topK));
        return db.query(sql.toString(), (rs, n) -> new SearchHit(rs.getString("chunk_id"), rs.getString("document_id"),
                rs.getString("revision_id"), rs.getString("content"), rs.getString("section_path"),
                Db.intObj(rs, "page_no"), rs.getString("parent_chunk_id"), rs.getDouble("score"),
                rs.getString("strategy_version"), rs.getString("embedding_version"), rs.getInt("ordinal")), params.toArray());
    }

    private void appendFilters(StringBuilder sql, List<Object> params, Map<String, Object> filters) {
        if (filters == null || filters.isEmpty()) {
            return;
        }
        if (filters.get("docId") != null) {
            sql.append(" AND document_id = ?");
            params.add(String.valueOf(filters.get("docId")));
        }
        if (filters.get("version") != null) {
            sql.append(" AND doc_version = ?");
            params.add(filters.get("version") instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(filters.get("version"))));
        }
        if (filters.get("strategyVersion") != null) {
            sql.append(" AND strategy_version = ?");
            params.add(String.valueOf(filters.get("strategyVersion")));
        }
        if (filters.get("updatedAfter") != null) {
            sql.append(" AND updated_at >= ?");
            params.add(parseInstantParam(filters.get("updatedAfter")));
        }
        if (filters.get("updatedBefore") != null) {
            sql.append(" AND updated_at <= ?");
            params.add(parseInstantParam(filters.get("updatedBefore")));
        }
        if (filters.get("tags") != null) {
            sql.append(" AND tags @> CAST(? AS jsonb)");
            params.add(com.example.kb.common.Json.toJson(List.of(String.valueOf(filters.get("tags")))));
        }
    }

    private Object parseInstantParam(Object value) {
        if (value instanceof Number n) {
            return new Timestamp(n.longValue());
        }
        try {
            return Timestamp.from(Instant.parse(String.valueOf(value)));
        } catch (Exception e) {
            throw new KbException(ErrorCode.RETRIEVAL_FILTER_INVALID, "时间过滤值必须是 ISO-8601 时间或毫秒时间戳");
        }
    }

    @Override
    public int countByDocument(String kbId, String snapshotId, String documentId) {
        String table = quote(tableName(kbId, snapshotId));
        if (!tableExists(table)) {
            return 0;
        }
        return (int) db.count("SELECT COUNT(*) FROM " + table + " WHERE document_id = ?", documentId);
    }

    @Override
    public String checksumByDocument(String kbId, String snapshotId, String documentId) {
        String table = quote(tableName(kbId, snapshotId));
        if (!tableExists(table)) {
            return "";
        }
        return db.jdbc().sql("SELECT COALESCE(md5(string_agg(chunk_id || ':' || md5(content), ',' ORDER BY chunk_id)), '') FROM " + table + " WHERE document_id = ?")
                .param(documentId).query(String.class).optional().orElse("");
    }

    @Override
    public void dropSnapshotIndex(String kbId, String snapshotId) {
        db.update("DROP TABLE IF EXISTS " + quote(tableName(kbId, snapshotId)));
    }

    @Override
    public boolean indexExists(String kbId, String snapshotId) {
        return tableExists(tableName(kbId, snapshotId));
    }

    @Override
    public Integer embeddingDimensions(String kbId, String snapshotId) {
        String raw = tableName(kbId, snapshotId);
        if (!tableExists(raw)) {
            return null;
        }
        return dimensionsOf(raw);
    }

    private Integer dimensionsOf(String raw) {
        Integer dims = db.jdbc().sql("SELECT a.atttypmod FROM pg_attribute a JOIN pg_class c ON c.oid = a.attrelid "
                        + "JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' "
                        + "AND c.relname = LEFT(?, 63) AND a.attname = 'embedding' AND NOT a.attisdropped")
                .param(raw).query(Integer.class).optional().orElse(null);
        return dims != null && dims > 0 ? dims : null;
    }

    @Override
    public java.util.Set<String> embeddingVersions(String kbId, String snapshotId) {
        String raw = tableName(kbId, snapshotId);
        if (!tableExists(raw)) {
            return java.util.Set.of();
        }
        String table = quote(raw);
        return new java.util.LinkedHashSet<>(db.jdbc().sql("SELECT DISTINCT embedding_version FROM " + table + " WHERE embedding_version IS NOT NULL")
                .query(String.class).list());
    }

    @Override
    public String resolveActiveSnapshot(String kbId) {
        Optional<String> target = release.findAliasTarget(aliasName(kbId), "VECTOR");
        if (target.isEmpty()) {
            return null;
        }
        String t = target.get();
        String prefix = kbId + "_";
        return t.startsWith(prefix) ? t.substring(prefix.length()) : null;
    }

    @Override
    public boolean healthy() {
        try {
            db.count("SELECT 1");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean tableExists(String table) {
        String raw = table.replace("\"", "");
        if (!Ids.isSafeId(raw)) {
            return false;
        }
        // PostgreSQL 会把标识符截断到 63 字节；带引号的完整名称在每条语句里的截断结果一致
        return db.count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name = LEFT(?, 63)", raw) > 0;
    }

    public static String arrayLiteral(List<String> values) {
        StringBuilder sb = new StringBuilder("{");
        if (values != null) {
            for (int i = 0; i < values.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                String v = values.get(i).replace("\\", "\\\\").replace("\"", "\\\"").replace("{", "\\{").replace("}", "\\}");
                sb.append('"').append(v).append('"');
            }
        }
        return sb.append('}').toString();
    }

    public static List<String> principalKeys(List<AclEntry> acl) {
        List<String> keys = new ArrayList<>();
        if (acl != null) {
            for (AclEntry e : acl) {
                keys.add(e.principalKey());
            }
        }
        return keys;
    }

    @SuppressWarnings("unused")
    private static List<String> actorKeys(com.example.kb.common.Actor actor) {
        return AclEvaluator.principalKeys(actor);
    }
}
