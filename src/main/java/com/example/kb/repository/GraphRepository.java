package com.example.kb.repository;

import com.example.kb.common.Ids;
import com.example.kb.common.Json;
import com.example.kb.domain.EntityRecord;
import com.example.kb.domain.RelationRecord;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** entity、entity_alias、entity_merge 和 relation 的持久化（图谱的事实来源，镜像到 Neo4j）。 */
@Repository
public class GraphRepository {

    private final Db db;

    public GraphRepository(Db db) {
        this.db = db;
    }

    private EntityRecord mapEntity(ResultSet rs, int n) throws SQLException {
        return new EntityRecord(rs.getString("id"), rs.getString("kb_id"), rs.getString("canonical_name"),
                rs.getString("normalized_name"), Json.toStringList(rs.getString("aliases")), rs.getString("type"),
                rs.getString("merged_into_id"), Db.instant(rs, "created_at"), Db.instant(rs, "updated_at"));
    }

    private RelationRecord mapRelation(ResultSet rs, int n) throws SQLException {
        return new RelationRecord(rs.getString("id"), rs.getString("kb_id"), rs.getString("source_id"),
                rs.getString("target_id"), rs.getString("type"), rs.getString("direction"),
                rs.getString("source_chunk_id"), rs.getDouble("confidence"), rs.getString("review_status"),
                rs.getString("extraction_channel"), rs.getString("snapshot_id"), Db.instant(rs, "created_at"),
                Db.instant(rs, "updated_at"));
    }

    // ---------- 实体 ----------

    public Optional<EntityRecord> findEntityByNormalizedName(String kbId, String normalizedName, String type) {
        return db.one("SELECT * FROM entity WHERE kb_id = ? AND normalized_name = ? AND type = ? AND merged_into_id IS NULL",
                this::mapEntity, kbId, normalizedName, type);
    }

    public Optional<EntityRecord> findEntityByNormalizedNameAnyType(String kbId, String normalizedName) {
        return db.one("SELECT * FROM entity WHERE kb_id = ? AND normalized_name = ? AND merged_into_id IS NULL ORDER BY created_at LIMIT 1",
                this::mapEntity, kbId, normalizedName);
    }

    public Optional<EntityRecord> findEntity(String id) {
        return db.one("SELECT * FROM entity WHERE id = ?", this::mapEntity, id);
    }

    public List<EntityRecord> listEntitiesByKb(String kbId) {
        return db.query("SELECT * FROM entity WHERE kb_id = ? AND merged_into_id IS NULL ORDER BY canonical_name", this::mapEntity, kbId);
    }

    public List<EntityRecord> listAllEntities() {
        return db.query("SELECT * FROM entity WHERE merged_into_id IS NULL ORDER BY created_at", this::mapEntity);
    }

    public void insertEntity(EntityRecord e) {
        db.update("INSERT INTO entity (id, kb_id, canonical_name, normalized_name, aliases, type, created_at, updated_at) VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?)",
                e.id(), e.kbId(), e.canonicalName(), e.normalizedName(), Json.toJson(e.aliases() == null ? List.of() : e.aliases()),
                e.type(), Db.ts(e.createdAt()), Db.ts(e.updatedAt()));
    }

    public void updateEntityAliases(String id, List<String> aliases, Instant now) {
        db.update("UPDATE entity SET aliases = CAST(? AS jsonb), updated_at = ? WHERE id = ?", Json.toJson(aliases), Db.ts(now), id);
    }

    public void updateEntityType(String id, String type, Instant now) {
        db.update("UPDATE entity SET type = ?, updated_at = ? WHERE id = ?", type, Db.ts(now), id);
    }

    public void setMergedInto(String sourceId, String targetId, Instant now) {
        db.update("UPDATE entity SET merged_into_id = ?, updated_at = ? WHERE id = ?", targetId, Db.ts(now), sourceId);
    }

    public void clearMergedInto(String sourceId, Instant now) {
        db.update("UPDATE entity SET merged_into_id = NULL, updated_at = ? WHERE id = ?", Db.ts(now), sourceId);
    }

    public void deleteEntity(String id) {
        db.update("DELETE FROM entity_alias WHERE entity_id = ?", id);
        db.update("DELETE FROM entity WHERE id = ?", id);
    }

    // ---------- 别名 ----------

    public Optional<String> findAliasOwner(String kbId, String normalizedAlias) {
        return db.jdbc().sql("SELECT entity_id FROM entity_alias WHERE kb_id = ? AND normalized = ?").params(kbId, normalizedAlias)
                .query(String.class).optional();
    }

    public List<String> listAliasesOfEntity(String entityId) {
        return db.jdbc().sql("SELECT alias FROM entity_alias WHERE entity_id = ? ORDER BY alias").param(entityId).query(String.class).list();
    }

    public void addAlias(String kbId, String entityId, String alias, String normalized) {
        db.update("INSERT INTO entity_alias (id, kb_id, entity_id, alias, normalized) VALUES (?, ?, ?, ?, ?) ON CONFLICT (kb_id, normalized) DO UPDATE SET entity_id = EXCLUDED.entity_id, alias = EXCLUDED.alias",
                Ids.newId(), kbId, entityId, alias, normalized);
    }

    public void reassignAliases(String fromEntityId, String toEntityId) {
        db.update("UPDATE entity_alias SET entity_id = ? WHERE entity_id = ?", toEntityId, fromEntityId);
    }

    public void deleteAliasesByEntity(String entityId) {
        db.update("DELETE FROM entity_alias WHERE entity_id = ?", entityId);
    }

    // ---------- 合并 ----------

    public String insertMerge(String kbId, String sourceId, String targetId, String operator, String status) {
        String id = Ids.newId();
        db.update("INSERT INTO entity_merge (id, kb_id, source_entity_id, target_entity_id, operator, status) VALUES (?, ?, ?, ?, ?, ?)",
                id, kbId, sourceId, targetId, operator, status);
        return id;
    }

    public Optional<Map<String, Object>> findMerge(String id) {
        return db.row("SELECT id, kb_id, source_entity_id, target_entity_id, operator, status, source_aliases::text AS source_aliases, rewritten_relation_ids::text AS rewritten_relation_ids, created_at, rolled_back_at FROM entity_merge WHERE id = ?", id);
    }

    public void updateMergeSourceAliases(String mergeId, List<String> aliases) {
        db.update("UPDATE entity_merge SET source_aliases = CAST(? AS jsonb) WHERE id = ?", Json.toJson(aliases == null ? List.of() : aliases), mergeId);
    }

    public void updateMergeRewrittenRelations(String mergeId, List<?> rewritten) {
        db.update("UPDATE entity_merge SET rewritten_relation_ids = CAST(? AS jsonb) WHERE id = ?",
                Json.toJson(rewritten == null ? List.of() : rewritten), mergeId);
    }

    public void updateRelationEndpointsById(String relationId, String sourceId, String targetId) {
        db.update("UPDATE relation SET source_id = ?, target_id = ? WHERE id = ?", sourceId, targetId, relationId);
    }

    public List<RelationRecord> listAllRelationsTouchingEntity(String entityId) {
        return db.query("SELECT * FROM relation WHERE source_id = ? OR target_id = ? ORDER BY created_at",
                this::mapRelation, entityId, entityId);
    }

    public void moveAlias(String kbId, String normalized, String entityId) {
        db.update("UPDATE entity_alias SET entity_id = ? WHERE kb_id = ? AND normalized = ?", entityId, kbId, normalized);
    }

    public List<Map<String, Object>> listMerges(String kbId) {
        return db.rows("SELECT id, kb_id, source_entity_id, target_entity_id, operator, status, created_at, rolled_back_at FROM entity_merge WHERE kb_id = ? ORDER BY created_at DESC", kbId);
    }

    public void rollbackMerge(String id, Instant now) {
        db.update("UPDATE entity_merge SET status = 'ROLLED_BACK', rolled_back_at = ? WHERE id = ?", Db.ts(now), id);
    }

    // ---------- 关系 ----------

    public Optional<RelationRecord> findRelation(String id) {
        return db.one("SELECT * FROM relation WHERE id = ?", this::mapRelation, id);
    }

    public Optional<RelationRecord> findRelationByTriple(String kbId, String sourceId, String targetId, String type) {
        return findRelationByTriple(kbId, null, sourceId, targetId, type);
    }

    public Optional<RelationRecord> findRelationByTriple(String kbId, String snapshotId, String sourceId, String targetId, String type) {
        if (snapshotId == null || snapshotId.isBlank()) {
            return db.one("SELECT * FROM relation WHERE kb_id = ? AND source_id = ? AND target_id = ? AND type = ? ORDER BY confidence DESC LIMIT 1",
                    this::mapRelation, kbId, sourceId, targetId, type);
        }
        return db.one("SELECT * FROM relation WHERE kb_id = ? AND snapshot_id = ? AND source_id = ? AND target_id = ? AND type = ? ORDER BY confidence DESC LIMIT 1",
                this::mapRelation, kbId, snapshotId, sourceId, targetId, type);
    }

    public void insertRelation(RelationRecord r) {
        db.update("INSERT INTO relation (id, kb_id, source_id, target_id, type, direction, source_chunk_id, confidence, review_status, extraction_channel, snapshot_id, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                r.id(), r.kbId(), r.sourceId(), r.targetId(), r.type(), r.direction(), r.sourceChunkId(),
                r.confidence(), r.reviewStatus(), r.extractionChannel(), r.snapshotId(), Db.ts(r.createdAt()), Db.ts(r.updatedAt()));
    }

    public void updateRelation(String id, double confidence, String reviewStatus, String extractionChannel, Instant now) {
        db.update("UPDATE relation SET confidence = ?, review_status = ?, extraction_channel = ?, updated_at = ? WHERE id = ?",
                confidence, reviewStatus, extractionChannel, Db.ts(now), id);
    }

    /** 更新快照构建产出的关系，包括其快照和来源分块。 */
    public void updateRelationForBuild(String id, double confidence, String reviewStatus, String extractionChannel,
                                       String direction, String sourceChunkId, String snapshotId, Instant now) {
        db.update("UPDATE relation SET confidence = ?, review_status = ?, extraction_channel = ?, direction = ?, "
                        + "source_chunk_id = COALESCE(?, source_chunk_id), snapshot_id = COALESCE(?, snapshot_id), updated_at = ? WHERE id = ?",
                confidence, reviewStatus, extractionChannel, direction, sourceChunkId, snapshotId, Db.ts(now), id);
    }

    public void updateRelationCorrection(String id, String sourceId, String targetId, String type, double confidence,
                                         String direction, String reviewStatus, Instant now) {
        db.update("UPDATE relation SET source_id = ?, target_id = ?, type = ?, confidence = ?, direction = ?, review_status = ?, updated_at = ? WHERE id = ?",
                sourceId, targetId, type, confidence, direction, reviewStatus, Db.ts(now), id);
    }

    public void updateRelationReview(String id, String reviewStatus, Instant now) {
        db.update("UPDATE relation SET review_status = ?, updated_at = ? WHERE id = ?", reviewStatus, Db.ts(now), id);
    }

    public List<RelationRecord> listRelationsByKb(String kbId) {
        return listRelationsByKb(kbId, null);
    }

    public List<RelationRecord> listRelationsByKb(String kbId, String snapshotId) {
        if (snapshotId == null || snapshotId.isBlank()) {
            return db.query("SELECT * FROM relation WHERE kb_id = ? ORDER BY created_at", this::mapRelation, kbId);
        }
        return db.query("SELECT * FROM relation WHERE kb_id = ? AND snapshot_id = ? ORDER BY created_at",
                this::mapRelation, kbId, snapshotId);
    }

    /** 关联实体名分页查询关系，可按关键字/类型/审核状态过滤。 */
    public List<Map<String, Object>> pageRelationsByKb(String kbId, String q, String type, String reviewStatus, int limit, int offset) {
        return pageRelationsByKb(kbId, null, q, type, reviewStatus, limit, offset);
    }

    public List<Map<String, Object>> pageRelationsByKb(String kbId, String snapshotId, String q, String type, String reviewStatus, int limit, int offset) {
        List<Object> params = new ArrayList<>();
        String where = relationWhere(kbId, snapshotId, q, type, reviewStatus, params);
        params.add(limit);
        params.add(offset);
        return db.rows("SELECT r.*, s.canonical_name AS source_name, t.canonical_name AS target_name FROM relation r "
                + "LEFT JOIN entity s ON s.id = r.source_id LEFT JOIN entity t ON t.id = r.target_id "
                + where + " ORDER BY r.updated_at DESC, r.id LIMIT ? OFFSET ?", params.toArray());
    }

    public long countRelationsByKb(String kbId, String q, String type, String reviewStatus) {
        return countRelationsByKb(kbId, null, q, type, reviewStatus);
    }

    public long countRelationsByKb(String kbId, String snapshotId, String q, String type, String reviewStatus) {
        List<Object> params = new ArrayList<>();
        String where = relationWhere(kbId, snapshotId, q, type, reviewStatus, params);
        return db.count("SELECT COUNT(*) FROM relation r LEFT JOIN entity s ON s.id = r.source_id "
                + "LEFT JOIN entity t ON t.id = r.target_id " + where, params.toArray());
    }

    private static String relationWhere(String kbId, String snapshotId, String q, String type, String reviewStatus, List<Object> params) {
        StringBuilder where = new StringBuilder(" WHERE r.kb_id = ?");
        params.add(kbId);
        if (snapshotId != null && !snapshotId.isBlank()) {
            where.append(" AND r.snapshot_id = ?");
            params.add(snapshotId);
        }
        if (type != null && !type.isBlank()) {
            where.append(" AND UPPER(r.type) = ?");
            params.add(type.trim().toUpperCase(java.util.Locale.ROOT));
        }
        if (reviewStatus != null && !reviewStatus.isBlank()) {
            where.append(" AND UPPER(r.review_status) = ?");
            params.add(reviewStatus.trim().toUpperCase(java.util.Locale.ROOT));
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase(java.util.Locale.ROOT) + "%";
            where.append(" AND (LOWER(COALESCE(s.canonical_name, '')) LIKE ? OR LOWER(COALESCE(t.canonical_name, '')) LIKE ? "
                    + "OR LOWER(r.type) LIKE ? OR LOWER(r.id) LIKE ?)");
            params.add(like);
            params.add(like);
            params.add(like);
            params.add(like);
        }
        return where.toString();
    }

    public List<RelationRecord> listEffectiveRelationsByKb(String kbId) {
        return listEffectiveRelationsByKb(kbId, null);
    }

    public List<RelationRecord> listEffectiveRelationsByKb(String kbId, String snapshotId) {
        if (snapshotId == null || snapshotId.isBlank()) {
            return db.query("SELECT * FROM relation WHERE kb_id = ? AND review_status = 'APPROVED' ORDER BY created_at", this::mapRelation, kbId);
        }
        return db.query("SELECT * FROM relation WHERE kb_id = ? AND snapshot_id = ? AND review_status = 'APPROVED' ORDER BY created_at",
                this::mapRelation, kbId, snapshotId);
    }

    public List<RelationRecord> listRelationsTouchingEntity(String entityId) {
        return listRelationsTouchingEntity(entityId, null);
    }

    public List<RelationRecord> listRelationsTouchingEntity(String entityId, String snapshotId) {
        if (snapshotId == null || snapshotId.isBlank()) {
            return db.query("SELECT * FROM relation WHERE (source_id = ? OR target_id = ?) AND review_status = 'APPROVED' ORDER BY created_at",
                    this::mapRelation, entityId, entityId);
        }
        return db.query("SELECT * FROM relation WHERE (source_id = ? OR target_id = ?) AND snapshot_id = ? AND review_status = 'APPROVED' ORDER BY created_at",
                this::mapRelation, entityId, entityId, snapshotId);
    }

    /** 删除知识库中不再被任何关系引用的实体。 */
    public int deleteUnusedEntities(String kbId) {
        return db.update("DELETE FROM entity e WHERE e.kb_id = ? AND NOT EXISTS (SELECT 1 FROM relation r WHERE r.source_id = e.id OR r.target_id = e.id)", kbId);
    }

    public List<RelationRecord> listRelationsByChunk(String chunkId) {
        return db.query("SELECT * FROM relation WHERE source_chunk_id = ?", this::mapRelation, chunkId);
    }

    public void updateRelationEndpoints(String fromEntityId, String toEntityId) {
        db.update("UPDATE relation SET source_id = ? WHERE source_id = ?", toEntityId, fromEntityId);
        db.update("UPDATE relation SET target_id = ? WHERE target_id = ?", toEntityId, fromEntityId);
    }

    public void deleteRelationsByChunk(String chunkId) {
        db.update("DELETE FROM relation WHERE source_chunk_id = ?", chunkId);
    }

    public void deleteRelationsBySnapshot(String kbId, String snapshotId) {
        db.update("DELETE FROM relation WHERE kb_id = ? AND snapshot_id = ?", kbId, snapshotId);
    }

    public void deleteRelationsByKb(String kbId) {
        db.update("DELETE FROM relation WHERE kb_id = ?", kbId);
    }

    public void deleteEntityAliases(String kbId) {
        db.update("DELETE FROM entity_alias WHERE kb_id = ?", kbId);
    }

    // ---------- K-08 人工质量标注 ----------

    public void upsertQualityAnnotation(String kbId, String targetType, String targetId, String verdict,
                                        Boolean directionCorrect, String operator, String note) {
        db.update("INSERT INTO graph_quality_annotation (id, kb_id, target_type, target_id, verdict, direction_correct, operator, note) VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (kb_id, target_type, target_id) DO UPDATE SET verdict = EXCLUDED.verdict, direction_correct = EXCLUDED.direction_correct, operator = EXCLUDED.operator, note = EXCLUDED.note, updated_at = now()",
                com.example.kb.common.Ids.newId(), kbId, targetType, targetId, verdict, directionCorrect, operator, note);
    }

    public List<Map<String, Object>> listQualityAnnotations(String kbId) {
        return db.rows("SELECT id, kb_id, target_type, target_id, verdict, direction_correct, operator, note, created_at, updated_at FROM graph_quality_annotation WHERE kb_id = ? ORDER BY target_type, target_id", kbId);
    }

    public void deleteEntitiesByKb(String kbId) {
        db.update("DELETE FROM entity WHERE kb_id = ?", kbId);
    }
}
