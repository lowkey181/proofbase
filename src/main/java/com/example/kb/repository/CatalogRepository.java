package com.example.kb.repository;

import com.example.kb.common.Ids;
import com.example.kb.common.Json;
import com.example.kb.domain.AclEntry;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.DocumentRevision;
import com.example.kb.domain.Kb;
import com.example.kb.domain.ParsedDocument;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** 知识库、ACL 条目、用户、文档及其 revision。 */
@Repository
public class CatalogRepository {

    private final Db db;

    public CatalogRepository(Db db) {
        this.db = db;
    }

    // ---------- 用户 ----------

    public void ensureUser(String userId, String name) {
        db.update("INSERT INTO app_user (id, name, status) VALUES (?, ?, 'ACTIVE') ON CONFLICT (id) DO NOTHING",
                userId, name == null ? userId : name);
    }

    public List<String> rolesOf(String userId) {
        return db.jdbc().sql("SELECT role_id FROM user_role WHERE user_id = ?").param(userId)
                .query(String.class).list();
    }

    // ---------- acl ----------

    public List<AclEntry> findAcl(String resourceType, String resourceId) {
        return db.query("SELECT principal_type, principal_id, permission FROM acl_entry WHERE resource_type = ? AND resource_id = ? ORDER BY principal_type, principal_id",
                (rs, n) -> new AclEntry(com.example.kb.domain.PrincipalType.valueOf(rs.getString(1)), rs.getString(2),
                        com.example.kb.domain.Permission.valueOf(rs.getString(3))), resourceType, resourceId);
    }

    public void replaceAcl(String resourceType, String resourceId, List<AclEntry> entries) {
        db.update("DELETE FROM acl_entry WHERE resource_type = ? AND resource_id = ?", resourceType, resourceId);
        if (entries == null) {
            return;
        }
        for (AclEntry e : entries) {
            db.update("INSERT INTO acl_entry (id, resource_type, resource_id, principal_type, principal_id, permission) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (resource_type, resource_id, principal_type, principal_id) DO UPDATE SET permission = EXCLUDED.permission",
                    Ids.newId(), resourceType, resourceId, e.principalType().name(), e.principalId(), e.permission().name());
        }
    }

    public void addAclEntry(String resourceType, String resourceId, AclEntry e) {
        db.update("INSERT INTO acl_entry (id, resource_type, resource_id, principal_type, principal_id, permission) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (resource_type, resource_id, principal_type, principal_id) DO UPDATE SET permission = EXCLUDED.permission",
                Ids.newId(), resourceType, resourceId, e.principalType().name(), e.principalId(), e.permission().name());
    }

    // ---------- 知识库 ----------

    private Kb mapKb(ResultSet rs, int n) throws SQLException {
        return new Kb(rs.getString("id"), rs.getString("name"), rs.getString("owner_id"),
                Json.toList(rs.getString("acl"), AclEntry.class), rs.getString("default_strategy"),
                Json.toMap(rs.getString("chunk_config")), rs.getString("description"),
                Db.instant(rs, "created_at"), Db.instant(rs, "updated_at"));
    }

    public void insertKb(Kb kb) {
        db.update("INSERT INTO kb (id, name, owner_id, acl, default_strategy, chunk_config, description, created_at, updated_at) VALUES (?, ?, ?, CAST(? AS jsonb), ?, CAST(? AS jsonb), ?, ?, ?)",
                kb.id(), kb.name(), kb.ownerId(), Json.toJson(kb.acl()), kb.defaultStrategy(),
                kb.chunkConfig() == null ? null : Json.toJson(kb.chunkConfig()), kb.description(), Db.ts(kb.createdAt()), Db.ts(kb.updatedAt()));
    }

    public Optional<Kb> findKb(String id) {
        return db.one("SELECT * FROM kb WHERE id = ? AND deleted_at IS NULL", this::mapKb, id);
    }

    public Optional<Kb> findKbIncludingDeleted(String id) {
        return db.one("SELECT * FROM kb WHERE id = ?", this::mapKb, id);
    }

    public Optional<Kb> findKbByNameAndOwner(String ownerId, String name) {
        return db.one("SELECT * FROM kb WHERE owner_id = ? AND name = ? AND deleted_at IS NULL", this::mapKb, ownerId, name);
    }

    public List<Kb> listKbs() {
        return db.query("SELECT * FROM kb WHERE deleted_at IS NULL ORDER BY created_at DESC", this::mapKb);
    }

    public void updateKb(Kb kb) {
        db.update("UPDATE kb SET name = ?, acl = CAST(? AS jsonb), default_strategy = ?, chunk_config = CAST(? AS jsonb), description = ?, updated_at = ? WHERE id = ?",
                kb.name(), Json.toJson(kb.acl()), kb.defaultStrategy(),
                kb.chunkConfig() == null ? null : Json.toJson(kb.chunkConfig()), kb.description(), Db.ts(kb.updatedAt()), kb.id());
    }

    public void softDeleteKb(String id, Instant now) {
        db.update("UPDATE kb SET deleted_at = ?, updated_at = ? WHERE id = ?", Db.ts(now), Db.ts(now), id);
    }

    public List<Kb> listDeletedKbs() {
        return db.query("SELECT * FROM kb WHERE deleted_at IS NOT NULL ORDER BY updated_at DESC", this::mapKb);
    }

    public void restoreKb(String id, Instant now) {
        db.update("UPDATE kb SET deleted_at = NULL, updated_at = ? WHERE id = ?", Db.ts(now), id);
    }

    public int restoreDocumentsByKb(String kbId, Instant now) {
        return db.update("UPDATE document SET deleted_at = NULL, updated_at = ? WHERE kb_id = ? AND deleted_at IS NOT NULL",
                Db.ts(now), kbId);
    }

    /** 每个知识库的有效文档数（知识库列表用，避免每张卡片发一次请求）。 */
    public Map<String, Long> countActiveDocumentsByKb() {
        Map<String, Long> out = new java.util.LinkedHashMap<>();
        for (Map<String, Object> row : db.rows("SELECT kb_id, COUNT(*) AS cnt FROM document WHERE deleted_at IS NULL GROUP BY kb_id")) {
            out.put(String.valueOf(row.get("kb_id")), row.get("cnt") instanceof Number n ? n.longValue() : 0L);
        }
        return out;
    }

    // ---------- 文档 ----------

    private DocumentRecord mapDoc(ResultSet rs, int n) throws SQLException {
        return new DocumentRecord(rs.getString("id"), rs.getString("kb_id"), rs.getString("title"),
                rs.getString("source_uri"), rs.getString("source_name"), rs.getString("file_type"),
                Json.toStringList(rs.getString("tags")), Json.toList(rs.getString("acl"), AclEntry.class),
                rs.getString("active_revision_id"), Db.instant(rs, "deleted_at"), rs.getString("created_by"),
                Db.instant(rs, "created_at"), Db.instant(rs, "updated_at"), Db.instant(rs, "indexed_at"),
                rs.getString("index_revision_id"), rs.getString("index_snapshot_id"), Json.toMap(rs.getString("metadata")));
    }

    public void insertDocument(DocumentRecord d) {
        db.update("INSERT INTO document (id, kb_id, title, source_uri, source_name, file_type, tags, acl, active_revision_id, created_by, created_at, updated_at, metadata) VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), ?, ?, ?, ?, CAST(? AS jsonb))",
                d.id(), d.kbId(), d.title(), d.sourceUri(), d.sourceName(), d.fileType(), Json.toJson(d.tags()),
                Json.toJson(d.acl()), d.activeRevisionId(), d.createdBy(), Db.ts(d.createdAt()), Db.ts(d.updatedAt()),
                Json.toJson(d.metadata() == null ? Map.of() : d.metadata()));
    }

    public Optional<DocumentRecord> findDocument(String id, boolean includeDeleted) {
        String sql = includeDeleted ? "SELECT * FROM document WHERE id = ?" : "SELECT * FROM document WHERE id = ? AND deleted_at IS NULL";
        return db.one(sql, this::mapDoc, id);
    }

    public List<DocumentRecord> listDocumentsByKb(String kbId, boolean includeDeleted) {
        String sql = includeDeleted ? "SELECT * FROM document WHERE kb_id = ? ORDER BY created_at"
                : "SELECT * FROM document WHERE kb_id = ? AND deleted_at IS NULL ORDER BY created_at";
        return db.query(sql, this::mapDoc, kbId);
    }

    public List<DocumentRecord> listAllActiveDocuments() {
        return db.query("SELECT * FROM document WHERE deleted_at IS NULL ORDER BY kb_id, created_at", this::mapDoc);
    }

    public List<DocumentRecord> listDocumentsByIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", ids.stream().map(x -> "?").toList());
        return db.query("SELECT * FROM document WHERE id IN (" + placeholders + ")", this::mapDoc, ids.toArray());
    }

    public void updateDocumentMeta(String id, String title, List<String> tags, List<AclEntry> acl, Map<String, Object> metadata, Instant now) {
        db.update("UPDATE document SET title = ?, tags = CAST(? AS jsonb), acl = CAST(? AS jsonb), metadata = CAST(? AS jsonb), updated_at = ? WHERE id = ?",
                title, Json.toJson(tags), Json.toJson(acl), Json.toJson(metadata == null ? Map.of() : metadata), Db.ts(now), id);
    }

    public void updateDocumentAcl(String id, List<AclEntry> acl, Instant now) {
        db.update("UPDATE document SET acl = CAST(? AS jsonb), updated_at = ? WHERE id = ?", Json.toJson(acl), Db.ts(now), id);
    }

    public void updateDocumentSource(String id, String sourceUri, String sourceName, String fileType) {
        db.update("UPDATE document SET source_uri = ?, source_name = ?, file_type = ? WHERE id = ?", sourceUri, sourceName, fileType, id);
    }

    public void updateDocumentIndexInfo(String id, String revisionId, String snapshotId, Instant indexedAt) {
        db.update("UPDATE document SET index_revision_id = ?, index_snapshot_id = ?, indexed_at = ? WHERE id = ?",
                revisionId, snapshotId, Db.ts(indexedAt), id);
    }

    public long countStaleDocuments(Instant threshold) {
        String effective = "GREATEST(updated_at, COALESCE(NULLIF(metadata->>'sourceUpdatedAt', '')::timestamptz, updated_at))";
        return db.count("SELECT COUNT(*) FROM document WHERE deleted_at IS NULL AND " + effective + " < ? AND (indexed_at IS NULL OR indexed_at < " + effective + ")", Db.ts(threshold));
    }

    public void updateDocumentSourceUpdatedAt(String id, Instant sourceUpdatedAt, Instant now) {
        db.update("UPDATE document SET metadata = jsonb_set(COALESCE(metadata, '{}'::jsonb), '{sourceUpdatedAt}', to_jsonb(CAST(? AS text))), updated_at = ? WHERE id = ?",
                sourceUpdatedAt.toString(), Db.ts(now), id);
    }

    public void touchDocumentUpdatedAt(String id, Instant now) {
        db.update("UPDATE document SET updated_at = ? WHERE id = ?", Db.ts(now), id);
    }

    public void softDeleteDocument(String id, Instant now) {
        db.update("UPDATE document SET deleted_at = ?, updated_at = ? WHERE id = ? AND deleted_at IS NULL", Db.ts(now), Db.ts(now), id);
    }

    /** active_revision_id 的 CAS 推进（B-04）：被其他写入方抢先改动时返回 false。 */
    public boolean compareAndSetActiveRevision(String docId, String expectedOld, String newRevisionId, Instant now) {
        int rows;
        if (expectedOld == null) {
            rows = db.update("UPDATE document SET active_revision_id = ?, updated_at = ? WHERE id = ? AND active_revision_id IS NULL",
                    newRevisionId, Db.ts(now), docId);
        } else {
            rows = db.update("UPDATE document SET active_revision_id = ?, updated_at = ? WHERE id = ? AND active_revision_id = ?",
                    newRevisionId, Db.ts(now), docId, expectedOld);
        }
        return rows == 1;
    }

    public void forceSetActiveRevision(String docId, String revisionId, Instant now) {
        db.update("UPDATE document SET active_revision_id = ?, updated_at = ? WHERE id = ?", revisionId, Db.ts(now), docId);
    }

    // ---------- document_revision ----------

    private DocumentRevision mapRev(ResultSet rs, int n) throws SQLException {
        ParsedDocument parsed = null;
        String pr = rs.getString("parse_result");
        if (pr != null && !pr.isBlank()) {
            parsed = Json.fromJson(pr, ParsedDocument.class);
        }
        return new DocumentRevision(rs.getString("id"), rs.getString("document_id"), rs.getInt("version"),
                rs.getString("status"), rs.getString("created_by"), Db.instant(rs, "created_at"),
                Db.instant(rs, "updated_at"), rs.getString("parse_status"), rs.getString("parse_error"),
                Db.intObj(rs, "page_count"), parsed, Json.toMap(rs.getString("parse_meta")));
    }

    public void insertRevision(DocumentRevision r) {
        db.update("INSERT INTO document_revision (id, document_id, version, status, created_by, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                r.id(), r.documentId(), r.version(), r.status(), r.createdBy(), Db.ts(r.createdAt()), Db.ts(r.updatedAt()));
    }

    public Optional<DocumentRevision> findRevision(String id) {
        return db.one("SELECT * FROM document_revision WHERE id = ?", this::mapRev, id);
    }

    public List<DocumentRevision> listRevisions(String documentId) {
        return db.query("SELECT * FROM document_revision WHERE document_id = ? ORDER BY version DESC", this::mapRev, documentId);
    }

    public Optional<DocumentRevision> latestRevision(String documentId) {
        return db.one("SELECT * FROM document_revision WHERE document_id = ? ORDER BY version DESC LIMIT 1", this::mapRev, documentId);
    }

    public void updateRevisionStatus(String id, String status, Instant now) {
        db.update("UPDATE document_revision SET status = ?, updated_at = ? WHERE id = ?", status, Db.ts(now), id);
    }

    public void resetRevisionForReparse(String id, Instant now) {
        db.update("UPDATE document_revision SET status = 'DRAFT', parse_status = NULL, parse_error = NULL, parse_result = NULL, updated_at = ? WHERE id = ?", Db.ts(now), id);
    }

    public void updateRevisionParse(String id, String status, String parseStatus, String parseError, Integer pageCount,
                                    ParsedDocument parsed, Map<String, Object> parseMeta, Instant now) {
        db.update("UPDATE document_revision SET status = ?, parse_status = ?, parse_error = ?, page_count = ?, parse_result = CAST(? AS jsonb), parse_meta = CAST(? AS jsonb), updated_at = ? WHERE id = ?",
                status, parseStatus, parseError, pageCount, parsed == null ? null : Json.toJson(parsed),
                parseMeta == null ? null : Json.toJson(parseMeta), Db.ts(now), id);
    }

    public int nextRevisionVersion(String documentId) {
        return (int) db.count("SELECT COALESCE(MAX(version), 0) + 1 FROM document_revision WHERE document_id = ?", documentId);
    }
}
