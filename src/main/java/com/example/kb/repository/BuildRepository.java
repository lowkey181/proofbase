package com.example.kb.repository;

import com.example.kb.common.Json;
import com.example.kb.domain.BuildTask;
import com.example.kb.domain.Snapshot;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** build_task、snapshot 和 artifact 的持久化。 */
@Repository
public class BuildRepository {

    private final Db db;

    public BuildRepository(Db db) {
        this.db = db;
    }

    private BuildTask mapTask(ResultSet rs, int n) throws SQLException {
        return new BuildTask(rs.getString("id"), rs.getString("kb_id"), rs.getString("snapshot_id"),
                rs.getString("mode"), rs.getString("status"), rs.getString("stage"),
                Json.toMap(rs.getString("checkpoint")), rs.getString("error_code"), rs.getString("error_message"),
                rs.getString("created_by"), Db.instant(rs, "created_at"), Db.instant(rs, "updated_at"));
    }

    private Snapshot mapSnapshot(ResultSet rs, int n) throws SQLException {
        return new Snapshot(rs.getString("id"), rs.getString("kb_id"), rs.getString("build_task_id"),
                rs.getString("status"), rs.getInt("chunk_count"), rs.getInt("doc_count"),
                Json.toMap(rs.getString("metrics_json")), Db.instant(rs, "created_at"), Db.instant(rs, "updated_at"));
    }

    public void insertTask(BuildTask t) {
        db.update("INSERT INTO build_task (id, kb_id, snapshot_id, mode, status, stage, checkpoint, created_by, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?)",
                t.id(), t.kbId(), t.snapshotId(), t.mode(), t.status(), t.stage(),
                Json.toJson(t.checkpoint() == null ? Map.of() : t.checkpoint()), t.createdBy(),
                Db.ts(t.createdAt()), Db.ts(t.updatedAt()));
    }

    public Optional<BuildTask> findTask(String id) {
        return db.one("SELECT * FROM build_task WHERE id = ?", this::mapTask, id);
    }

    public List<BuildTask> listTasksByKb(String kbId) {
        return db.query("SELECT * FROM build_task WHERE kb_id = ? ORDER BY created_at DESC", this::mapTask, kbId);
    }

    public List<BuildTask> listTasks(String kbId, String status, int limit, int offset) {
        StringBuilder sql = new StringBuilder("SELECT * FROM build_task WHERE 1 = 1");
        java.util.List<Object> params = new java.util.ArrayList<>();
        if (kbId != null && !kbId.isBlank()) {
            sql.append(" AND kb_id = ?");
            params.add(kbId);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            params.add(status.toUpperCase());
        }
        sql.append(" ORDER BY created_at DESC LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);
        return db.query(sql.toString(), this::mapTask, params.toArray());
    }

    public long countTasks(String kbId, String status) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM build_task WHERE 1 = 1");
        java.util.List<Object> params = new java.util.ArrayList<>();
        if (kbId != null && !kbId.isBlank()) {
            sql.append(" AND kb_id = ?");
            params.add(kbId);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            params.add(status.toUpperCase());
        }
        return db.count(sql.toString(), params.toArray());
    }

    public void updateTaskState(String id, String status, String stage, Map<String, Object> checkpoint,
                                String errorCode, String errorMessage, Instant now) {
        db.update("UPDATE build_task SET status = ?, stage = ?, checkpoint = CAST(? AS jsonb), error_code = ?, error_message = ?, updated_at = ? WHERE id = ?",
                status, stage, Json.toJson(checkpoint == null ? Map.of() : checkpoint), errorCode, errorMessage, Db.ts(now), id);
    }

    public void updateTaskSnapshot(String id, String snapshotId, Instant now) {
        db.update("UPDATE build_task SET snapshot_id = ?, updated_at = ? WHERE id = ?", snapshotId, Db.ts(now), id);
    }

    public List<BuildTask> listUnfinishedTasks() {
        return db.query("SELECT * FROM build_task WHERE status IN ('PENDING', 'RUNNING', 'FAILED') ORDER BY created_at", this::mapTask);
    }

    public void insertSnapshot(Snapshot s) {
        db.update("INSERT INTO snapshot (id, kb_id, build_task_id, status, chunk_count, doc_count, metrics_json, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?)",
                s.id(), s.kbId(), s.buildTaskId(), s.status(), s.chunkCount(), s.docCount(),
                Json.toJson(s.metrics() == null ? Map.of() : s.metrics()), Db.ts(s.createdAt()), Db.ts(s.updatedAt()));
    }

    public Optional<Snapshot> findSnapshot(String id) {
        return db.one("SELECT * FROM snapshot WHERE id = ?", this::mapSnapshot, id);
    }

    public List<Snapshot> listSnapshotsByKb(String kbId) {
        return db.query("SELECT * FROM snapshot WHERE kb_id = ? ORDER BY created_at DESC", this::mapSnapshot, kbId);
    }

    public void updateSnapshotStatus(String id, String status, Instant now) {
        db.update("UPDATE snapshot SET status = ?, updated_at = ? WHERE id = ?", status, Db.ts(now), id);
    }

    public void updateSnapshotCounts(String id, int chunkCount, int docCount, Map<String, Object> metrics, Instant now) {
        db.update("UPDATE snapshot SET chunk_count = ?, doc_count = ?, metrics_json = CAST(? AS jsonb), updated_at = ? WHERE id = ?",
                chunkCount, docCount, Json.toJson(metrics == null ? Map.of() : metrics), Db.ts(now), id);
    }

    public List<Snapshot> listSnapshotsOlderThan(Instant cutoff) {
        return db.query("SELECT * FROM snapshot WHERE created_at < ? AND status <> 'BUILDING' ORDER BY created_at", this::mapSnapshot, Db.ts(cutoff));
    }

    public long countSnapshotsByKb(String kbId) {
        return db.count("SELECT COUNT(*) FROM snapshot WHERE kb_id = ?", kbId);
    }

    public void markSnapshotPurged(String snapshotId, Instant now) {
        db.update("UPDATE snapshot SET metrics_json = jsonb_set(COALESCE(metrics_json, '{}'::jsonb), '{purged}', 'true'::jsonb), updated_at = ? WHERE id = ?",
                Db.ts(now), snapshotId);
    }

    public void markArtifactsPurged(String snapshotId) {
        db.update("UPDATE artifact SET status = 'PURGED' WHERE snapshot_id = ? AND status <> 'PURGED'", snapshotId);
    }

    public Optional<Snapshot> latestSnapshot(String kbId) {
        return db.one("SELECT * FROM snapshot WHERE kb_id = ? ORDER BY created_at DESC LIMIT 1", this::mapSnapshot, kbId);
    }

    public Optional<Snapshot> latestValidSnapshot(String kbId) {
        return db.one("SELECT * FROM snapshot WHERE kb_id = ? AND status IN ('VALIDATED','PUBLISHED','ROLLED_BACK') ORDER BY created_at DESC LIMIT 1",
                this::mapSnapshot, kbId);
    }

    // ---------- 产物 ----------

    public void insertArtifact(String snapshotId, String type, String uri, String checksum, String status) {
        db.update("INSERT INTO artifact (id, snapshot_id, type, uri, checksum, status) VALUES (?, ?, ?, ?, ?, ?)",
                com.example.kb.common.Ids.newId(), snapshotId, type, uri, checksum, status);
    }

    public void updateArtifactStatusBySnapshot(String snapshotId, String type, String status) {
        db.update("UPDATE artifact SET status = ? WHERE snapshot_id = ? AND type = ?", status, snapshotId, type);
    }

    public List<Map<String, Object>> listArtifacts(String snapshotId) {
        return db.rows("SELECT id, snapshot_id, type, uri, checksum, status, created_at FROM artifact WHERE snapshot_id = ? ORDER BY created_at", snapshotId);
    }
}
