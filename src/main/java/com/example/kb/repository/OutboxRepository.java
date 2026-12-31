package com.example.kb.repository;

import com.example.kb.common.Ids;
import com.example.kb.common.Json;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** outbox_event、dead_letter、processed_event、patrols 和 system_state。 */
@Repository
public class OutboxRepository {

    private final Db db;

    public OutboxRepository(Db db) {
        this.db = db;
    }

    public String enqueue(String aggregateId, String eventType, Map<String, Object> payload) {
        // 幂等入队：同一 (event_type, aggregate_id) 已有待处理事件时复用它并刷新 payload，
        // 不重复堆积（比如按实体/关系反复发图谱同步）。
        Optional<String> pendingId = db.jdbc().sql("SELECT id FROM outbox_event WHERE event_type = ? AND aggregate_id = ? AND status = 'PENDING' ORDER BY created_at LIMIT 1")
                .params(eventType, aggregateId).query(String.class).optional();
        if (pendingId.isPresent()) {
            db.update("UPDATE outbox_event SET payload = CAST(? AS jsonb), next_retry_at = now(), updated_at = now() WHERE id = ?",
                    Json.toJson(payload == null ? Map.of() : payload), pendingId.get());
            return pendingId.get();
        }
        String id = Ids.newId();
        db.update("INSERT INTO outbox_event (id, aggregate_id, event_type, payload, status, retry_count, next_retry_at, created_at, updated_at) VALUES (?, ?, ?, CAST(? AS jsonb), 'PENDING', 0, now(), now(), now())",
                id, aggregateId, eventType, Json.toJson(payload == null ? Map.of() : payload));
        return id;
    }

    public List<Map<String, Object>> findDue(int limit) {
        return db.rows("SELECT id, aggregate_id, event_type, payload::text AS payload, retry_count, created_at FROM outbox_event WHERE status = 'PENDING' AND next_retry_at <= now() ORDER BY created_at LIMIT ?", limit);
    }

    /**
     * 用 FOR UPDATE SKIP LOCKED 加租约，为单个 worker 原子地认领到期事件，
     * 这样多个后端实例可以轮询同一个 outbox 而不会重复处理，挂掉的 worker 租约也会过期。
     */
    public List<Map<String, Object>> claimDue(int limit, String workerId, int leaseSeconds) {
        return db.rows("UPDATE outbox_event SET status = 'PROCESSING', locked_by = ?, locked_until = now() + (? * interval '1 second'), updated_at = now() "
                        + "WHERE id IN (SELECT id FROM outbox_event WHERE (status = 'PENDING' AND next_retry_at <= now()) "
                        + "OR (status = 'PROCESSING' AND (locked_until IS NULL OR locked_until < now())) "
                        + "ORDER BY created_at FOR UPDATE SKIP LOCKED LIMIT ?) "
                        + "RETURNING id, aggregate_id, event_type, payload::text AS payload, retry_count, created_at",
                workerId, Math.max(1, leaseSeconds), limit);
    }

    public List<Map<String, Object>> claimEvent(String id, String workerId, int leaseSeconds) {
        return db.rows("UPDATE outbox_event SET status = 'PROCESSING', locked_by = ?, locked_until = now() + (? * interval '1 second'), updated_at = now() "
                        + "WHERE id = ? AND ((status = 'PENDING' AND next_retry_at <= now()) "
                        + "OR (status = 'PROCESSING' AND (locked_until IS NULL OR locked_until < now()))) "
                        + "RETURNING id, aggregate_id, event_type, payload::text AS payload, retry_count, created_at",
                workerId, Math.max(1, leaseSeconds), id);
    }

    public Optional<Map<String, Object>> findEvent(String id) {
        return db.row("SELECT id, aggregate_id, event_type, payload::text AS payload, status, retry_count, next_retry_at, created_at, sent_at, last_error FROM outbox_event WHERE id = ?", id);
    }

    public void markSent(String id) {
        db.update("UPDATE outbox_event SET status = 'SENT', sent_at = now(), updated_at = now(), last_error = NULL, locked_by = NULL, locked_until = NULL WHERE id = ?", id);
    }

    /** 把事件标记为有意跳过（比如可选的图谱镜像离线）；不会进死信。 */
    public void markSkipped(String id, String reason) {
        db.update("UPDATE outbox_event SET status = 'SKIPPED', updated_at = now(), last_error = ?, locked_by = NULL, locked_until = NULL WHERE id = ?", reason, id);
    }

    public void markRetry(String id, int retryCount, Instant nextRetryAt, String lastError) {
        db.update("UPDATE outbox_event SET status = 'PENDING', retry_count = ?, next_retry_at = ?, last_error = ?, updated_at = now(), locked_by = NULL, locked_until = NULL WHERE id = ?",
                retryCount, Db.ts(nextRetryAt), lastError, id);
    }

    public void markFailed(String id, String lastError) {
        db.update("UPDATE outbox_event SET status = 'FAILED', last_error = ?, updated_at = now(), locked_by = NULL, locked_until = NULL WHERE id = ?", lastError, id);
    }

    public void resetForRedrive(String id) {
        db.update("UPDATE outbox_event SET status = 'PENDING', retry_count = 0, next_retry_at = now(), last_error = NULL, updated_at = now(), locked_by = NULL, locked_until = NULL WHERE id = ?", id);
    }

    public void deleteEvent(String id) {
        db.update("DELETE FROM outbox_event WHERE id = ?", id);
    }

    public boolean tryMarkProcessed(String eventId, String consumer) {
        int rows = db.update("INSERT INTO processed_event (event_id, consumer) VALUES (?, ?) ON CONFLICT (event_id, consumer) DO NOTHING", eventId, consumer);
        return rows == 1;
    }

    public boolean isProcessed(String eventId, String consumer) {
        return db.count("SELECT COUNT(*) FROM processed_event WHERE event_id = ? AND consumer = ?", eventId, consumer) > 0;
    }

    // ---------- 死信 ----------

    public void insertDeadLetter(String eventId, String reason) {
        // 每个事件一条未解决死信：重投后再次失败时更新已有记录。
        db.update("INSERT INTO dead_letter (id, event_id, reason, attempt_count, last_attempt_at) VALUES (?, ?, ?, 1, now()) "
                        + "ON CONFLICT (event_id) WHERE resolved_at IS NULL DO UPDATE SET reason = EXCLUDED.reason, "
                        + "attempt_count = dead_letter.attempt_count + 1, last_attempt_at = now()",
                Ids.newId(), eventId, reason);
    }

    public List<Map<String, Object>> listDeadLetters(int limit, int offset) {
        return db.rows("SELECT d.id, d.event_id, d.reason, d.created_at, d.resolved_at, d.resolution, e.event_type, e.aggregate_id, e.retry_count FROM dead_letter d LEFT JOIN outbox_event e ON e.id = d.event_id ORDER BY d.created_at DESC LIMIT ? OFFSET ?", limit, offset);
    }

    public long countDeadLetters() {
        return db.count("SELECT COUNT(*) FROM dead_letter");
    }

    public Optional<Map<String, Object>> findDeadLetter(String id) {
        return db.row("SELECT id, event_id, reason, created_at, resolved_at, resolution FROM dead_letter WHERE id = ?", id);
    }

    public Optional<Map<String, Object>> findUnresolvedDeadLetterByEvent(String eventId) {
        return db.row("SELECT id, event_id, reason FROM dead_letter WHERE event_id = ? AND resolved_at IS NULL ORDER BY created_at DESC LIMIT 1", eventId);
    }

    public void resolveDeadLetter(String id, String resolution) {
        db.update("UPDATE dead_letter SET resolved_at = now(), resolution = ? WHERE id = ?", resolution, id);
    }

    public void resolveDeadLettersByEvent(String eventId, String resolution) {
        db.update("UPDATE dead_letter SET resolved_at = now(), resolution = ? WHERE event_id = ? AND resolved_at IS NULL",
                resolution, eventId);
    }

    public List<Map<String, Object>> listUnresolvedDeadLetters(int limit) {
        return db.rows("SELECT d.id, d.event_id, d.reason, d.created_at, e.event_type, e.aggregate_id FROM dead_letter d LEFT JOIN outbox_event e ON e.id = d.event_id WHERE d.resolved_at IS NULL ORDER BY d.created_at LIMIT ?", limit);
    }

    public long countPending() {
        return db.count("SELECT COUNT(*) FROM outbox_event WHERE status = 'PENDING'");
    }

    public long unresolvedDlqCount() {
        return db.count("SELECT COUNT(*) FROM dead_letter WHERE resolved_at IS NULL");
    }

    public Optional<Instant> oldestPendingCreatedAt() {
        return db.jdbc().sql("SELECT MIN(created_at) FROM outbox_event WHERE status = 'PENDING'").query(java.sql.Timestamp.class).optional()
                .map(java.sql.Timestamp::toInstant);
    }

    public Optional<Instant> lastSentAt() {
        return db.jdbc().sql("SELECT MAX(sent_at) FROM outbox_event WHERE status = 'SENT'").query(java.sql.Timestamp.class).optional()
                .map(java.sql.Timestamp::toInstant);
    }

    /** 最老的、已至少尝试过一次的 PENDING 事件（queue 到 index 的等待时长）。 */
    public Optional<Instant> oldestRetriedPendingUpdatedAt() {
        return db.jdbc().sql("SELECT MIN(updated_at) FROM outbox_event WHERE status = 'PENDING' AND retry_count > 0")
                .query(java.sql.Timestamp.class).optional()
                .map(java.sql.Timestamp::toInstant);
    }

    // ---------- 巡检 ----------

    public void insertPatrol(int unresolvedCount, int redrivenCount, String note) {
        db.update("INSERT INTO dead_letter_patrol (id, unresolved_count, redriven_count, note) VALUES (?, ?, ?, ?)",
                Ids.newId(), unresolvedCount, redrivenCount, note);
    }

    public Optional<Integer> latestPatrolUnresolvedCount() {
        return db.row("SELECT unresolved_count FROM dead_letter_patrol ORDER BY run_at DESC LIMIT 1")
                .map(row -> row.get("unresolved_count") instanceof Number n ? n.intValue() : null);
    }

    public List<Map<String, Object>> listPatrols(int limit) {
        return db.rows("SELECT id, run_at, unresolved_count, redriven_count, note FROM dead_letter_patrol ORDER BY run_at DESC LIMIT ?", limit);
    }

    // ---------- 系统状态 ----------

    public Optional<String> getState(String key) {
        return db.jdbc().sql("SELECT value FROM system_state WHERE key = ?").param(key).query(String.class).optional();
    }

    public void setState(String key, String value) {
        db.update("INSERT INTO system_state (key, value, updated_at) VALUES (?, ?, now()) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()", key, value);
    }

    public Map<String, Object> rowToMap(ResultSet rs) throws SQLException {
        return Map.of("id", rs.getString("id"));
    }
}
