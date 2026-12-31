package com.example.kb.repository;

import com.example.kb.common.Json;
import com.example.kb.domain.Deployment;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** 发布记录和索引别名（发布指针）。 */
@Repository
public class ReleaseRepository {

    private final Db db;

    public ReleaseRepository(Db db) {
        this.db = db;
    }

    private Deployment map(ResultSet rs, int n) throws SQLException {
        return new Deployment(rs.getString("id"), rs.getString("kb_id"), rs.getString("snapshot_id"),
                rs.getInt("version"), rs.getString("status"), rs.getInt("gray_ratio"), rs.getBoolean("dual_run"),
                rs.getString("operator"), rs.getString("gray_metrics") == null ? null : Json.toMap(rs.getString("gray_metrics")),
                Db.instant(rs, "paused_at"), Db.instant(rs, "activated_at"), Db.instant(rs, "rolled_back_at"),
                Db.instant(rs, "created_at"));
    }

    public void insertDeployment(Deployment d) {
        db.update("INSERT INTO deployment (id, kb_id, snapshot_id, version, status, gray_ratio, dual_run, operator, gray_metrics, paused_at, activated_at, rolled_back_at, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?)",
                d.id(), d.kbId(), d.snapshotId(), d.version(), d.status(), d.grayRatio(), d.dualRun(), d.operator(),
                d.grayMetrics() == null ? null : Json.toJson(d.grayMetrics()), Db.ts(d.pausedAt()), Db.ts(d.activatedAt()),
                Db.ts(d.rolledBackAt()), Db.ts(d.createdAt()));
    }

    public Optional<Deployment> findDeployment(String id) {
        return db.one("SELECT * FROM deployment WHERE id = ?", this::map, id);
    }

    public List<Deployment> listDeployments(String kbId) {
        return db.query("SELECT * FROM deployment WHERE kb_id = ? ORDER BY created_at DESC, version DESC", this::map, kbId);
    }

    public Optional<Deployment> currentActive(String kbId) {
        return db.one("SELECT * FROM deployment WHERE kb_id = ? AND status = 'ACTIVE' ORDER BY created_at DESC LIMIT 1", this::map, kbId);
    }

    public Optional<Deployment> currentGraying(String kbId) {
        return db.one("SELECT * FROM deployment WHERE kb_id = ? AND status IN ('GRAYING','PAUSED') ORDER BY created_at DESC LIMIT 1", this::map, kbId);
    }

    public List<Deployment> listByStatus(String status) {
        return db.query("SELECT * FROM deployment WHERE status = ? ORDER BY created_at", this::map, status);
    }

    public void updateStatus(String id, String status, Instant now) {
        db.update("UPDATE deployment SET status = ? WHERE id = ?", status, id);
    }

    public void markSuperseded(String id) {
        db.update("UPDATE deployment SET status = 'SUPERSEDED' WHERE id = ?", id);
    }

    public void markRolledBack(String id, Instant now) {
        db.update("UPDATE deployment SET status = 'ROLLED_BACK', rolled_back_at = ? WHERE id = ?", Db.ts(now), id);
    }

    public void updateGray(String id, int grayRatio, boolean dualRun) {
        db.update("UPDATE deployment SET gray_ratio = ?, dual_run = ? WHERE id = ?", grayRatio, dualRun, id);
    }

    public void updateGrayMetrics(String id, Map<String, Object> metrics, Instant pausedAt) {
        db.update("UPDATE deployment SET gray_metrics = CAST(? AS jsonb), paused_at = ? WHERE id = ?",
                Json.toJson(metrics), Db.ts(pausedAt), id);
    }

    public int nextVersion(String kbId) {
        return (int) db.count("SELECT COALESCE(MAX(version), 0) + 1 FROM deployment WHERE kb_id = ?", kbId);
    }

    // ---------- 索引别名 ----------

    public void upsertAlias(String alias, String kind, String targetIndex) {
        db.update("INSERT INTO index_alias (alias, kind, target_index, updated_at) VALUES (?, ?, ?, now()) ON CONFLICT (alias, kind) DO UPDATE SET target_index = EXCLUDED.target_index, updated_at = now()",
                alias, kind, targetIndex);
    }

    public Optional<String> findAliasTarget(String alias, String kind) {
        return db.jdbc().sql("SELECT target_index FROM index_alias WHERE alias = ? AND kind = ?")
                .params(alias, kind).query(String.class).optional();
    }

    public List<Map<String, Object>> listAliases() {
        return db.rows("SELECT alias, kind, target_index, updated_at FROM index_alias ORDER BY alias, kind");
    }
}
