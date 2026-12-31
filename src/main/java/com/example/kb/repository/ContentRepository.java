package com.example.kb.repository;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.index.vector.PgVectorIndex;

import com.example.kb.common.Ids;
import com.example.kb.common.Json;
import com.example.kb.domain.AclEntry;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.ParsedTable;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** 分块和结构化表（D-10）。 */
@Repository
public class ContentRepository {

    private final Db db;

    public ContentRepository(Db db) {
        this.db = db;
    }

    // ---------- 分块 ----------

    private Chunk mapChunk(ResultSet rs, int n) throws SQLException {
        return new Chunk(rs.getString("id"), rs.getString("revision_id"), rs.getString("document_id"),
                rs.getString("kb_id"), rs.getInt("ordinal"), rs.getString("content"), rs.getInt("token_count"),
                rs.getString("embedding_model"), rs.getString("embedding_version"), rs.getString("strategy_name"),
                rs.getString("strategy_version"), rs.getString("section_path"), Db.intObj(rs, "page_no"),
                rs.getString("parent_chunk_id"), Json.toList(rs.getString("acl"), AclEntry.class),
                rs.getString("source_uri"), Db.intObj(rs, "doc_version"), Db.instant(rs, "created_at"));
    }

    public void insertChunk(Chunk c) {
        db.update("INSERT INTO chunk (id, revision_id, document_id, kb_id, ordinal, content, token_count, strategy_name, strategy_version, section_path, page_no, parent_chunk_id, acl, source_uri, doc_version, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?)",
                c.id(), c.revisionId(), c.documentId(), c.kbId(), c.ordinal(), c.content(), c.tokenCount(),
                c.strategyName(), c.strategyVersion(), c.sectionPath(), c.pageNo(), c.parentChunkId(),
                Json.toJson(c.acl()), c.sourceUri(), c.docVersion(), Db.ts(c.createdAt()));
    }

    public void insertChunks(List<Chunk> chunks) {
        for (Chunk c : chunks) {
            insertChunk(c);
        }
    }

    public Optional<Chunk> findChunk(String id) {
        return db.one("SELECT * FROM chunk WHERE id = ?", this::mapChunk, id);
    }

    public List<Chunk> findChunksByRevision(String revisionId) {
        return db.query("SELECT * FROM chunk WHERE revision_id = ? ORDER BY ordinal", this::mapChunk, revisionId);
    }

    public List<Chunk> findChunksByIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        String ph = String.join(",", ids.stream().map(x -> "?").toList());
        return db.query("SELECT * FROM chunk WHERE id IN (" + ph + ")", this::mapChunk, ids.toArray());
    }

    public List<Chunk> listChunksByDocument(String documentId) {
        return db.query("SELECT c.* FROM chunk c JOIN document d ON d.id = c.document_id AND c.revision_id = d.active_revision_id WHERE c.document_id = ? ORDER BY c.ordinal",
                this::mapChunk, documentId);
    }

    /** 知识库当前活跃 revision 里有分块包含该词项时返回 true（图谱质量评估用）。 */
    public boolean activeChunkContains(String kbId, String term) {
        if (term == null || term.isBlank()) {
            return false;
        }
        String escaped = term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return db.count("SELECT COUNT(*) FROM chunk c JOIN document d ON d.id = c.document_id AND c.revision_id = d.active_revision_id "
                + "WHERE d.kb_id = ? AND d.deleted_at IS NULL AND c.content ILIKE ? ESCAPE '\\' ",
                kbId, "%" + escaped + "%") > 0;
    }

    /** 知识库当前活跃 revision 中内容包含查询的分块（全局搜索用；ACL 由调用方校验）。 */
    public List<Chunk> searchActiveChunksByKb(String kbId, String query, int limit) {
        String escaped = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        int capped = Math.max(1, Math.min(limit, 50));
        return db.query("SELECT c.* FROM chunk c JOIN document d ON d.id = c.document_id AND c.revision_id = d.active_revision_id "
                + "WHERE d.kb_id = ? AND d.deleted_at IS NULL AND c.content ILIKE ? ESCAPE '\\' ORDER BY c.ordinal LIMIT ?",
                this::mapChunk, kbId, "%" + escaped + "%", capped);
    }

    public List<Chunk> listActiveChunksByKb(String kbId) {
        return db.query("SELECT c.* FROM chunk c JOIN document d ON d.id = c.document_id AND c.revision_id = d.active_revision_id WHERE d.kb_id = ? AND d.deleted_at IS NULL ORDER BY c.document_id, c.ordinal",
                this::mapChunk, kbId);
    }

    public List<Chunk> listActiveChunks() {
        return db.query("SELECT c.* FROM chunk c JOIN document d ON d.id = c.document_id AND c.revision_id = d.active_revision_id WHERE d.deleted_at IS NULL ORDER BY c.document_id, c.ordinal",
                this::mapChunk);
    }

    /**
     * R-11 精确匹配查询：找出原始文本包含查询串的活跃 revision 分块，
     * ACL 过滤和元数据过滤在 SQL 里完成，先过滤再返回候选（S-02）。
     */
    public List<Chunk> searchExactMatch(String kbId, String query, String actorId, String rolesArrayLiteral,
                                        Map<String, Object> filters, int limit) {
        return searchExactMatch(kbId, null, query, actorId, rolesArrayLiteral, filters, limit);
    }

    /**
     * R-11 精确匹配，传了 snapshotId 时限定在路由快照的目标 revision 内
     * （灰度和回滚路由不能读属于活跃发布的 document.active_revision_id）。
     */
    public List<Chunk> searchExactMatch(String kbId, String snapshotId, String query, String actorId, String rolesArrayLiteral,
                                        Map<String, Object> filters, int limit) {
        String escaped = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT c.* FROM chunk c JOIN document d ON d.id = c.document_id "
                + "WHERE d.kb_id = ? AND d.deleted_at IS NULL AND regexp_replace(c.content, '^【[^】]*】', '') ILIKE ? ESCAPE '\\' "
                + "AND EXISTS (SELECT 1 FROM jsonb_array_elements(c.acl) e WHERE (e->>'principalType' = 'USER' AND e->>'principalId' = ?) "
                + "OR (e->>'principalType' = 'ROLE' AND e->>'principalId' = ANY(CAST(? AS text[]))))");
        params.add(kbId);
        params.add("%" + escaped + "%");
        params.add(actorId);
        params.add(rolesArrayLiteral);
        if (snapshotId == null || snapshotId.isBlank()) {
            sql.append(" AND c.revision_id = d.active_revision_id");
        } else {
            sql.append(" AND c.revision_id = (SELECT kv.value FROM snapshot s, jsonb_each_text(COALESCE(s.metrics_json->'docRevisions', '{}'::jsonb)) kv WHERE s.id = ? AND kv.key = d.id)");
            params.add(snapshotId);
        }
        if (filters != null) {
            if (filters.get("docId") != null) {
                sql.append(" AND c.document_id = ?");
                params.add(String.valueOf(filters.get("docId")));
            }
            if (filters.get("docIds") != null) {
                List<String> ids = new ArrayList<>();
                Object raw = filters.get("docIds");
                if (raw instanceof java.util.Collection<?> col) {
                    for (Object o : col) {
                        ids.add(String.valueOf(o));
                    }
                } else {
                    for (String part : String.valueOf(raw).split("[,|\\s]+")) {
                        if (!part.isBlank()) {
                            ids.add(part);
                        }
                    }
                }
                if (ids.isEmpty()) {
                    sql.append(" AND 1 = 0");
                } else {
                    sql.append(" AND c.document_id = ANY(CAST(? AS text[]))");
                    params.add(PgVectorIndex.arrayLiteral(ids));
                }
            }
            if (filters.get("version") != null) {
                sql.append(" AND c.doc_version = ?");
                params.add(filters.get("version") instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(filters.get("version"))));
            }
            if (filters.get("strategyVersion") != null) {
                sql.append(" AND c.strategy_version = ?");
                params.add(String.valueOf(filters.get("strategyVersion")));
            }
            if (filters.get("tags") != null) {
                sql.append(" AND d.tags @> CAST(? AS jsonb)");
                params.add(Json.toJson(List.of(String.valueOf(filters.get("tags")))));
            }
            if (filters.get("fileName") != null) {
                sql.append(" AND LOWER(d.source_name) = LOWER(?)");
                params.add(String.valueOf(filters.get("fileName")));
            }
            if (filters.get("updatedAfter") != null) {
                sql.append(" AND d.updated_at >= ?");
                params.add(parseInstantParam(filters.get("updatedAfter")));
            }
            if (filters.get("updatedBefore") != null) {
                sql.append(" AND d.updated_at <= ?");
                params.add(parseInstantParam(filters.get("updatedBefore")));
            }
        }
        sql.append(" ORDER BY c.document_id, c.ordinal LIMIT ?");
        params.add(limit);
        return db.query(sql.toString(), this::mapChunk, params.toArray());
    }

    private Object parseInstantParam(Object value) {
        if (value instanceof Number n) {
            return new java.sql.Timestamp(n.longValue());
        }
        try {
            return java.sql.Timestamp.from(java.time.Instant.parse(String.valueOf(value)));
        } catch (Exception e) {
            throw new KbException(ErrorCode.RETRIEVAL_FILTER_INVALID, "时间过滤值必须是 ISO-8601 时间或毫秒时间戳");
        }
    }

    public int deleteChunksByRevision(String revisionId) {
        return db.update("DELETE FROM chunk WHERE revision_id = ?", revisionId);
    }

    public long countChunksByRevision(String revisionId) {
        return db.count("SELECT COUNT(*) FROM chunk WHERE revision_id = ?", revisionId);
    }

    public int clearEmbeddingsByRevision(String revisionId) {
        return db.update("UPDATE chunk SET embedding = NULL, embedding_model = NULL, embedding_version = NULL WHERE revision_id = ?", revisionId);
    }

    public void updateChunkEmbedding(String chunkId, float[] embedding, String model, String version) {
        db.update("UPDATE chunk SET embedding = CAST(? AS vector), embedding_model = ?, embedding_version = ? WHERE id = ?",
                vectorLiteral(embedding), model, version, chunkId);
    }

    public Optional<float[]> findEmbedding(String chunkId) {
        return db.row("SELECT embedding::text AS e FROM chunk WHERE id = ? AND embedding IS NOT NULL", chunkId)
                .map(m -> parseVector(String.valueOf(m.get("e"))));
    }

    public List<Chunk> findChunksMissingEmbedding(String revisionId, String embeddingVersion, int dimensions) {
        return db.query("SELECT * FROM chunk WHERE revision_id = ? AND (embedding IS NULL OR embedding_version IS NULL OR embedding_version <> ? OR (embedding IS NOT NULL AND vector_dims(embedding) <> ?)) ORDER BY ordinal",
                this::mapChunk, revisionId, embeddingVersion, Math.max(1, dimensions));
    }

    public List<String> distinctEmbeddingVersions(String revisionId) {
        return db.jdbc().sql("SELECT DISTINCT embedding_version FROM chunk WHERE revision_id = ? AND embedding_version IS NOT NULL")
                .param(revisionId).query(String.class).list();
    }

    public int updateChunkAclByDocument(String documentId, List<AclEntry> acl) {
        return db.update("UPDATE chunk SET acl = CAST(? AS jsonb) WHERE document_id = ?", Json.toJson(acl), documentId);
    }

    public List<Map<String, Object>> aclRowsByDocument(String documentId) {
        return db.rows("SELECT DISTINCT acl::text AS acl FROM chunk WHERE document_id = ?", documentId);
    }

    public long countAclMismatch() {
        return db.count("SELECT COUNT(DISTINCT d.id) FROM document d JOIN chunk c ON c.document_id = d.id WHERE d.deleted_at IS NULL AND c.acl::text <> d.acl::text");
    }

    public long countChunks() {
        return db.count("SELECT COUNT(*) FROM chunk");
    }

    // ---------- 结构化表 ----------

    public void replaceTables(String documentId, String revisionId, List<ParsedTable> tables) {
        db.update("DELETE FROM data_table WHERE revision_id = ?", revisionId);
        if (tables == null) {
            return;
        }
        for (ParsedTable t : tables) {
            String tableId = Ids.newId();
            db.update("INSERT INTO data_table (id, document_id, revision_id, sheet_name, columns_json, row_count, unit) VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?, ?)",
                    tableId, documentId, revisionId, t.sheetName(), Json.toJson(t.columns()), t.rows().size(), t.unit());
            int rowNo = 1;
            for (Map<String, Object> row : t.rows()) {
                db.update("INSERT INTO data_row (id, table_id, row_no, values_json) VALUES (?, ?, ?, CAST(? AS jsonb))",
                        Ids.newId(), tableId, rowNo++, Json.toJson(row));
            }
        }
    }

    public List<Map<String, Object>> findTablesByRevision(String revisionId) {
        return db.rows("SELECT id, document_id, revision_id, sheet_name, columns_json::text AS columns_json, row_count, unit FROM data_table WHERE revision_id = ? ORDER BY created_at, sheet_name",
                revisionId);
    }

    public Optional<Map<String, Object>> findTable(String tableId) {
        return db.row("SELECT id, document_id, revision_id, sheet_name, columns_json::text AS columns_json, row_count, unit FROM data_table WHERE id = ?", tableId);
    }

    public List<Map<String, Object>> findTablesByKb(String kbId) {
        return db.rows("SELECT t.id, t.document_id, t.revision_id, t.sheet_name, t.columns_json::text AS columns_json, t.row_count, t.unit FROM data_table t JOIN document d ON d.id = t.document_id AND t.revision_id = d.active_revision_id WHERE d.kb_id = ? AND d.deleted_at IS NULL ORDER BY t.created_at",
                kbId);
    }

    public List<Map<String, Object>> findRows(String tableId) {
        return db.rows("SELECT row_no, values_json::text AS values_json FROM data_row WHERE table_id = ? ORDER BY row_no", tableId);
    }

    public static String vectorLiteral(float[] v) {
        StringBuilder sb = new StringBuilder(v.length * 10 + 2);
        sb.append('[');
        for (int i = 0; i < v.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(v[i]);
        }
        sb.append(']');
        return sb.toString();
    }

    public static float[] parseVector(String text) {
        if (text == null) {
            return new float[0];
        }
        String s = text.trim();
        if (s.startsWith("[")) {
            s = s.substring(1);
        }
        if (s.endsWith("]")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.isBlank()) {
            return new float[0];
        }
        String[] parts = s.split(",");
        float[] out = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            out[i] = Float.parseFloat(parts[i].trim());
        }
        return out;
    }

    public static float[] normalize(float[] v) {
        double norm = 0;
        for (float x : v) {
            norm += x * x;
        }
        norm = Math.sqrt(norm);
        if (norm == 0) {
            return v;
        }
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) {
            out[i] = (float) (v[i] / norm);
        }
        return out;
    }

    public static List<Chunk> emptyIfNull(List<Chunk> chunks) {
        return chunks == null ? new ArrayList<>() : chunks;
    }
}
