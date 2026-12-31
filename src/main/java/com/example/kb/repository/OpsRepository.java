package com.example.kb.repository;

import com.example.kb.common.Ids;
import com.example.kb.common.Json;
import com.example.kb.domain.ReviewTaskRecord;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** review_task、audit_log 和对账相关表。 */
@Repository
public class OpsRepository {

    private final Db db;

    public OpsRepository(Db db) {
        this.db = db;
    }

    // ---------- 审核任务 ----------

    private ReviewTaskRecord mapReview(ResultSet rs, int n) throws SQLException {
        return new ReviewTaskRecord(rs.getString("id"), rs.getString("type"), rs.getString("target_type"),
                rs.getString("target_id"), Json.toMap(rs.getString("payload")), rs.getString("status"),
                rs.getString("decision"), rs.getString("operator"), rs.getString("comment"),
                Db.instant(rs, "created_at"), Db.instant(rs, "resolved_at"));
    }

    public String insertReview(String type, String targetType, String targetId, Map<String, Object> payload) {
        String id = Ids.newId();
        db.update("INSERT INTO review_task (id, type, target_type, target_id, payload, status) VALUES (?, ?, ?, ?, CAST(? AS jsonb), 'PENDING')",
                id, type, targetType, targetId, Json.toJson(payload == null ? Map.of() : payload));
        return id;
    }

    public boolean hasPendingReviewContaining(String type, Map<String, Object> payloadSubset) {
        return db.count("SELECT COUNT(*) FROM review_task WHERE type = ? AND status = 'PENDING' AND payload @> CAST(? AS jsonb)",
                type, Json.toJson(payloadSubset == null ? Map.of() : payloadSubset)) > 0;
    }

    public Optional<ReviewTaskRecord> findReview(String id) {
        return db.one("SELECT * FROM review_task WHERE id = ?", this::mapReview, id);
    }

    public List<ReviewTaskRecord> listReviews(String status, String type, int limit, int offset) {
        StringBuilder sql = new StringBuilder("SELECT * FROM review_task WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            params.add(status);
        }
        if (type != null && !type.isBlank()) {
            sql.append(" AND type = ?");
            params.add(type);
        }
        sql.append(" ORDER BY created_at DESC LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);
        return db.query(sql.toString(), this::mapReview, params.toArray());
    }

    public long countReviews(String status, String type) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM review_task WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            params.add(status);
        }
        if (type != null && !type.isBlank()) {
            sql.append(" AND type = ?");
            params.add(type);
        }
        return db.count(sql.toString(), params.toArray());
    }

    public void resolveReview(String id, String decision, String operator, String comment, Instant now) {
        db.update("UPDATE review_task SET status = 'RESOLVED', decision = ?, operator = ?, comment = ?, resolved_at = ? WHERE id = ?",
                decision, operator, comment, Db.ts(now), id);
    }

    // ---------- 审计 ----------

    public void insertAudit(String docId, String changeType, String operator, String result, String errorMessage,
                            String traceId, Map<String, Object> detail) {
        db.update("INSERT INTO audit_log (id, doc_id, change_type, timestamp, operator, result, error_message, trace_id, detail) VALUES (?, ?, ?, now(), ?, ?, ?, ?, CAST(? AS jsonb))",
                Ids.newId(), docId, changeType, operator, result, errorMessage, traceId,
                detail == null ? null : Json.toJson(detail));
    }

    public List<Map<String, Object>> queryAudit(String docId, String changeType, String operator, Instant from, Instant to,
                                                String traceId, int limit, int offset) {
        StringBuilder sql = new StringBuilder("SELECT id, doc_id, change_type, timestamp, operator, result, error_message, trace_id, detail::text AS detail FROM audit_log WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        if (docId != null && !docId.isBlank()) {
            sql.append(" AND doc_id = ?");
            params.add(docId);
        }
        if (changeType != null && !changeType.isBlank()) {
            sql.append(" AND change_type = ?");
            params.add(changeType);
        }
        if (operator != null && !operator.isBlank()) {
            sql.append(" AND operator = ?");
            params.add(operator);
        }
        if (from != null) {
            sql.append(" AND timestamp >= ?");
            params.add(Db.ts(from));
        }
        if (to != null) {
            sql.append(" AND timestamp <= ?");
            params.add(Db.ts(to));
        }
        if (traceId != null && !traceId.isBlank()) {
            sql.append(" AND trace_id = ?");
            params.add(traceId);
        }
        sql.append(" ORDER BY timestamp DESC LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);
        return db.rows(sql.toString(), params.toArray());
    }

    public long countAudit(String docId, String changeType, String operator, Instant from, Instant to, String traceId) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM audit_log WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        if (docId != null && !docId.isBlank()) {
            sql.append(" AND doc_id = ?");
            params.add(docId);
        }
        if (changeType != null && !changeType.isBlank()) {
            sql.append(" AND change_type = ?");
            params.add(changeType);
        }
        if (operator != null && !operator.isBlank()) {
            sql.append(" AND operator = ?");
            params.add(operator);
        }
        if (from != null) {
            sql.append(" AND timestamp >= ?");
            params.add(Db.ts(from));
        }
        if (to != null) {
            sql.append(" AND timestamp <= ?");
            params.add(Db.ts(to));
        }
        if (traceId != null && !traceId.isBlank()) {
            sql.append(" AND trace_id = ?");
            params.add(traceId);
        }
        return db.count(sql.toString(), params.toArray());
    }

    // ---------- 对账 ----------

    public String insertReconcileRun(String kbId, String status) {
        String id = Ids.newId();
        db.update("INSERT INTO reconcile_run (id, kb_id, status) VALUES (?, ?, ?)", id, kbId, status);
        return id;
    }

    public void finishReconcileRun(String id, String status, int diffCount) {
        db.update("UPDATE reconcile_run SET status = ?, diff_count = ?, finished_at = now() WHERE id = ?", status, diffCount, id);
    }

    public Optional<Map<String, Object>> findReconcileRun(String id) {
        return db.row("SELECT id, kb_id, status, started_at, finished_at, diff_count FROM reconcile_run WHERE id = ?", id);
    }

    public List<Map<String, Object>> listReconcileRuns(int limit, int offset) {
        return db.rows("SELECT id, kb_id, status, started_at, finished_at, diff_count FROM reconcile_run ORDER BY started_at DESC LIMIT ? OFFSET ?", limit, offset);
    }

    public long countReconcileRuns() {
        return db.count("SELECT COUNT(*) FROM reconcile_run");
    }

    public String insertReconcileDiff(String runId, String documentId, String revisionId, String storeType,
                                      String diffType, String status, String detail) {
        return insertReconcileDiff(runId, null, documentId, revisionId, storeType, diffType, status, detail);
    }

    public String insertReconcileDiff(String runId, String snapshotId, String documentId, String revisionId, String storeType,
                                      String diffType, String status, String detail) {
        String id = Ids.newId();
        db.update("INSERT INTO reconcile_diff (id, run_id, snapshot_id, document_id, revision_id, store_type, diff_type, status, detail) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, runId, snapshotId, documentId, revisionId, storeType, diffType, status, detail);
        return id;
    }

    public Optional<Map<String, Object>> findDiff(String id) {
        return db.row("SELECT id, run_id, document_id, revision_id, snapshot_id, store_type, diff_type, status, repaired_at, detail FROM reconcile_diff WHERE id = ?", id);
    }

    public void markDiffRepaired(String id) {
        db.update("UPDATE reconcile_diff SET status = 'REPAIRED', repaired_at = now() WHERE id = ?", id);
    }

    public void markDiffIgnored(String id) {
        db.update("UPDATE reconcile_diff SET status = 'IGNORED' WHERE id = ?", id);
    }

    public int ignoreOpenDiffsBySnapshot(String snapshotId) {
        return db.update("UPDATE reconcile_diff SET status = 'IGNORED' WHERE snapshot_id = ? AND status = 'OPEN'", snapshotId);
    }

    public List<Map<String, Object>> listDiffs(int limit, int offset) {
        return db.rows("SELECT id, run_id, document_id, revision_id, snapshot_id, store_type, diff_type, status, repaired_at, detail FROM reconcile_diff ORDER BY id DESC LIMIT ? OFFSET ?", limit, offset);
    }

    public long countDiffs() {
        return db.count("SELECT COUNT(*) FROM reconcile_diff");
    }

    public List<Map<String, Object>> listDiffsByRun(String runId) {
        return db.rows("SELECT id, run_id, document_id, revision_id, snapshot_id, store_type, diff_type, status, repaired_at, detail FROM reconcile_diff WHERE run_id = ? ORDER BY id", runId);
    }

    public long countOpenPartialDiffs() {
        return db.count("SELECT COUNT(DISTINCT document_id || ':' || revision_id) FROM reconcile_diff WHERE status = 'OPEN'");
    }
}
