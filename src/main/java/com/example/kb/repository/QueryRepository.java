package com.example.kb.repository;

import com.example.kb.common.Ids;
import com.example.kb.common.Json;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** query_log、feedback、conversation 和 conversation_message。 */
@Repository
public class QueryRepository {

    private final Db db;

    public QueryRepository(Db db) {
        this.db = db;
    }

    public void upsertQueryLog(String traceId, String kbId, String actorId, String query, String intent,
                               Map<String, Object> stages, Map<String, Object> answer, List<String> citedChunkIds,
                               List<String> modelNames, int promptTokens, int completionTokens, double cost,
                               double latencyMs, Double firstTokenMs, boolean degraded, boolean exactMatch,
                               String deploymentId, String snapshotId, boolean grayHit, boolean dualRun,
                               Map<String, Object> routing) {
        db.update("INSERT INTO query_log (trace_id, kb_id, actor_id, query, intent, stages_json, answer_json, cited_chunk_ids, model_names, prompt_tokens, completion_tokens, cost, latency_ms, first_token_ms, degraded, exact_match, deployment_id, snapshot_id, gray_hit, dual_run, routing_json) VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), CAST(? AS jsonb), CAST(? AS jsonb), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) ON CONFLICT (trace_id) DO UPDATE SET stages_json = EXCLUDED.stages_json, answer_json = EXCLUDED.answer_json, cited_chunk_ids = EXCLUDED.cited_chunk_ids, model_names = EXCLUDED.model_names, prompt_tokens = EXCLUDED.prompt_tokens, completion_tokens = EXCLUDED.completion_tokens, cost = EXCLUDED.cost, latency_ms = EXCLUDED.latency_ms, first_token_ms = EXCLUDED.first_token_ms, degraded = EXCLUDED.degraded, exact_match = EXCLUDED.exact_match, deployment_id = EXCLUDED.deployment_id, snapshot_id = EXCLUDED.snapshot_id, gray_hit = EXCLUDED.gray_hit, dual_run = EXCLUDED.dual_run, routing_json = EXCLUDED.routing_json WHERE query_log.actor_id IS NOT DISTINCT FROM EXCLUDED.actor_id",
                traceId, kbId, actorId, query, intent, Json.toJson(stages == null ? Map.of() : stages),
                Json.toJson(answer == null ? Map.of() : answer), Json.toJson(citedChunkIds == null ? List.of() : citedChunkIds),
                Json.toJson(modelNames == null ? List.of() : modelNames), promptTokens, completionTokens, cost,
                latencyMs, firstTokenMs, degraded, exactMatch, deploymentId, snapshotId, grayHit, dualRun,
                Json.toJson(routing == null ? Map.of() : routing));
    }

    public Optional<Map<String, Object>> findQueryLog(String traceId) {
        return db.row("SELECT trace_id, kb_id, actor_id, query, intent, stages_json::text AS stages_json, prompt_json::text AS prompt_json, answer_json::text AS answer_json, cited_chunk_ids::text AS cited_chunk_ids, model_names::text AS model_names, prompt_tokens, completion_tokens, cost, latency_ms, first_token_ms, degraded, exact_match, deployment_id, snapshot_id, gray_hit, dual_run, routing_json::text AS routing_json, created_at FROM query_log WHERE trace_id = ?", traceId);
    }

    public void updateQueryPrompt(String traceId, Map<String, Object> prompt) {
        db.update("UPDATE query_log SET prompt_json = CAST(? AS jsonb) WHERE trace_id = ?", Json.toJson(prompt == null ? Map.of() : prompt), traceId);
    }

    public void updateQueryAnswer(String traceId, Map<String, Object> answer, List<String> citedChunkIds,
                                  List<String> modelNames, int promptTokens, int completionTokens, double cost,
                                  double latencyMs, Double firstTokenMs, boolean degraded, boolean exactMatch) {
        db.update("UPDATE query_log SET answer_json = CAST(? AS jsonb), cited_chunk_ids = CAST(? AS jsonb), model_names = CAST(? AS jsonb), prompt_tokens = ?, completion_tokens = ?, cost = ?, latency_ms = ?, first_token_ms = ?, degraded = ?, exact_match = ? WHERE trace_id = ?",
                Json.toJson(answer == null ? Map.of() : answer), Json.toJson(citedChunkIds == null ? List.of() : citedChunkIds),
                Json.toJson(modelNames == null ? List.of() : modelNames), promptTokens, completionTokens, cost, latencyMs,
                firstTokenMs, degraded, exactMatch, traceId);
    }

    public long countQueriesSince(Instant since) {
        return countQueriesSince(since, null);
    }

    public long countQueriesSince(Instant since, String kbId) {
        if (kbId == null || kbId.isBlank()) {
            return db.count("SELECT COUNT(*) FROM query_log WHERE created_at >= ?", Db.ts(since));
        }
        return db.count("SELECT COUNT(*) FROM query_log WHERE created_at >= ? AND kb_id = ?", Db.ts(since), kbId);
    }

    public long countHitQueriesSince(Instant since) {
        return countHitQueriesSince(since, null);
    }

    public long countHitQueriesSince(Instant since, String kbId) {
        if (kbId == null || kbId.isBlank()) {
            return db.count("SELECT COUNT(*) FROM query_log WHERE created_at >= ? AND cited_chunk_ids IS NOT NULL AND jsonb_array_length(cited_chunk_ids) > 0", Db.ts(since));
        }
        return db.count("SELECT COUNT(*) FROM query_log WHERE created_at >= ? AND kb_id = ? AND cited_chunk_ids IS NOT NULL AND jsonb_array_length(cited_chunk_ids) > 0", Db.ts(since), kbId);
    }

    public Optional<Double> avgLatencySince(Instant since) {
        return avgLatencySince(since, null);
    }

    public Optional<Double> avgLatencySince(Instant since, String kbId) {
        if (kbId == null || kbId.isBlank()) {
            return db.row("SELECT AVG(latency_ms) AS v FROM query_log WHERE created_at >= ?", Db.ts(since))
                    .map(m -> m.get("v") == null ? null : ((Number) m.get("v")).doubleValue());
        }
        return db.row("SELECT AVG(latency_ms) AS v FROM query_log WHERE created_at >= ? AND kb_id = ?", Db.ts(since), kbId)
                .map(m -> m.get("v") == null ? null : ((Number) m.get("v")).doubleValue());
    }

    public Optional<Double> avgCitationAccuracySince(Instant since) {
        return db.row("SELECT AVG(citation_accuracy) AS v FROM eval_case_result WHERE run_id IN (SELECT id FROM eval_run WHERE created_at >= ?) AND citation_accuracy IS NOT NULL", Db.ts(since))
                .map(m -> m.get("v") == null ? null : ((Number) m.get("v")).doubleValue());
    }

    /**
     * 最近一次产生了引用的 SUCCEEDED 评测运行的引用准确率样本：
     * 返回该运行自己的分子（正确引用数）和分母（总引用数）。没有引用的运行会被跳过，
     * 空跑或没有结论的评测不会把运维指标冻住或清零。
     */
    public Optional<Map<String, Object>> latestCitationAccuracySample(String kbId) {
        String sql = "SELECT (metrics_json->'generation'->'citationAccuracy'->>'numerator')::double precision AS num, "
                + "(metrics_json->'generation'->'citationAccuracy'->>'denominator')::double precision AS den "
                + "FROM eval_run WHERE status = 'SUCCEEDED' "
                + "AND jsonb_typeof(metrics_json->'generation'->'citationAccuracy'->'denominator') = 'number' "
                + "AND (metrics_json->'generation'->'citationAccuracy'->>'denominator')::double precision > 0 "
                + (kbId != null && !kbId.isBlank() ? "AND kb_id = ? " : "")
                + "ORDER BY created_at DESC LIMIT 1";
        return kbId != null && !kbId.isBlank() ? db.row(sql, kbId) : db.row(sql);
    }

    /** 最近一次有结论的评测运行给出的真实引用准确率（正确引用数 / 总引用数）。 */
    public Optional<Double> latestCitationAccuracy(String kbId) {
        return latestCitationAccuracySample(kbId).flatMap(m -> {
            Object den = m.get("den");
            if (den == null || ((Number) den).doubleValue() <= 0) {
                return Optional.empty();
            }
            double num = m.get("num") == null ? 0.0 : ((Number) m.get("num")).doubleValue();
            return Optional.of(num / ((Number) den).doubleValue());
        });
    }

    /** O-02 / V-04：只统计人工审核过的样本的引用准确率（分母 = 已审核用例数）。 */
    public Optional<Double> avgHumanReviewedCitationAccuracySince(Instant since) {
        return db.row("SELECT AVG(CASE WHEN c.human_citation_correct IS NOT NULL THEN CASE WHEN c.human_citation_correct THEN 1.0 ELSE 0.0 END ELSE c.citation_accuracy END) AS v "
                        + "FROM eval_case_result c JOIN eval_run r ON r.id = c.run_id "
                        + "WHERE (c.human_verdict IS NOT NULL OR c.human_answer_correct IS NOT NULL OR c.human_citation_correct IS NOT NULL OR c.human_reviewed_at IS NOT NULL) "
                        + "AND (c.citation_accuracy IS NOT NULL OR c.human_citation_correct IS NOT NULL) AND r.created_at >= ?", Db.ts(since))
                .map(m -> m.get("v") == null ? null : ((Number) m.get("v")).doubleValue());
    }

    public long countHumanReviewedCasesSince(Instant since) {
        return countHumanReviewedCasesSince(since, null);
    }

    public long countHumanReviewedCasesSince(Instant since, String kbId) {
        if (kbId == null || kbId.isBlank()) {
            return db.count("SELECT COUNT(*) FROM eval_case_result c JOIN eval_run r ON r.id = c.run_id "
                    + "WHERE (c.human_verdict IS NOT NULL OR c.human_answer_correct IS NOT NULL OR c.human_citation_correct IS NOT NULL OR c.human_reviewed_at IS NOT NULL) AND r.created_at >= ?", Db.ts(since));
        }
        return db.count("SELECT COUNT(*) FROM eval_case_result c JOIN eval_run r ON r.id = c.run_id "
                + "WHERE (c.human_verdict IS NOT NULL OR c.human_answer_correct IS NOT NULL OR c.human_citation_correct IS NOT NULL OR c.human_reviewed_at IS NOT NULL) AND r.created_at >= ? AND r.kb_id = ?", Db.ts(since), kbId);
    }

    // ---------- B-07/B-08 灰度分组范围内的指标 ----------

    public long countQueriesForDeploymentSince(String deploymentId, Instant since) {
        return db.count("SELECT COUNT(*) FROM query_log WHERE deployment_id = ? AND created_at >= ?", deploymentId, Db.ts(since));
    }

    public long countHitQueriesForDeploymentSince(String deploymentId, Instant since) {
        return db.count("SELECT COUNT(*) FROM query_log WHERE deployment_id = ? AND created_at >= ? AND cited_chunk_ids IS NOT NULL AND jsonb_array_length(cited_chunk_ids) > 0", deploymentId, Db.ts(since));
    }

    public Optional<Double> avgLatencyForDeploymentSince(String deploymentId, Instant since) {
        return db.row("SELECT AVG(latency_ms) AS v FROM query_log WHERE deployment_id = ? AND created_at >= ?", deploymentId, Db.ts(since))
                .map(m -> m.get("v") == null ? null : ((Number) m.get("v")).doubleValue());
    }

    public long countFeedbackForDeploymentSince(String deploymentId, Instant since) {
        return db.count("SELECT COUNT(*) FROM feedback f JOIN query_log q ON q.trace_id = f.trace_id WHERE q.deployment_id = ? AND f.created_at >= ?", deploymentId, Db.ts(since));
    }

    public long countNegativeFeedbackForDeploymentSince(String deploymentId, Instant since) {
        return db.count("SELECT COUNT(*) FROM feedback f JOIN query_log q ON q.trace_id = f.trace_id WHERE q.deployment_id = ? AND f.created_at >= ? AND LOWER(f.rating) IN ('down','negative','bad','-1')", deploymentId, Db.ts(since));
    }

    public Optional<Double> avgCitationAccuracyForSnapshotSince(String snapshotId, Instant since) {
        return db.row("SELECT AVG(c.citation_accuracy) AS v FROM eval_case_result c JOIN eval_run r ON r.id = c.run_id WHERE r.snapshot_id = ? AND r.created_at >= ? AND c.citation_accuracy IS NOT NULL", snapshotId, Db.ts(since))
                .map(m -> m.get("v") == null ? null : ((Number) m.get("v")).doubleValue());
    }

    public List<Map<String, Object>> listDualRunRowsForDeploymentSince(String deploymentId, Instant since) {
        return db.rows("SELECT trace_id, stages_json::text AS stages_json FROM query_log WHERE deployment_id = ? AND dual_run = TRUE AND created_at >= ? ORDER BY created_at DESC LIMIT 5000", deploymentId, Db.ts(since));
    }

    /** 指标汇总/时间序列辅助：按时间桶聚合查询与反馈活动。 */
    public List<Map<String, Object>> timeseries(String metric, String kbId, Instant since, int bucketSeconds) {
        int bucket = Math.max(1, bucketSeconds);
        String sql;
        List<Object> params = new ArrayList<>();
        if ("negativeFeedback".equalsIgnoreCase(metric) || "feedback".equalsIgnoreCase(metric)) {
            sql = "SELECT to_timestamp(floor(extract(epoch FROM f.created_at) / ?) * ?) AS bucket, COUNT(*) AS count, "
                    + ("negativeFeedback".equalsIgnoreCase(metric)
                    ? "SUM(CASE WHEN LOWER(f.rating) IN ('down','negative','bad','-1') THEN 1 ELSE 0 END)" : "COUNT(*)")
                    + " AS value FROM feedback f JOIN query_log q ON q.trace_id = f.trace_id WHERE f.created_at >= ?";
            params.add(bucket); params.add(bucket); params.add(Db.ts(since));
            if (kbId != null && !kbId.isBlank()) {
                sql += " AND q.kb_id = ?";
                params.add(kbId);
            }
        } else {
            String valueExpr;
            if ("latencyMs".equalsIgnoreCase(metric)) {
                valueExpr = "AVG(latency_ms)";
            } else if ("hitRate".equalsIgnoreCase(metric)) {
                valueExpr = "AVG(CASE WHEN cited_chunk_ids IS NOT NULL AND jsonb_array_length(cited_chunk_ids) > 0 THEN 1.0 ELSE 0.0 END)";
            } else {
                valueExpr = "COUNT(*)";
            }
            sql = "SELECT to_timestamp(floor(extract(epoch FROM created_at) / ?) * ?) AS bucket, COUNT(*) AS count, "
                    + valueExpr + " AS value FROM query_log WHERE created_at >= ?";
            params.add(bucket); params.add(bucket); params.add(Db.ts(since));
            if (kbId != null && !kbId.isBlank()) {
                sql += " AND kb_id = ?";
                params.add(kbId);
            }
        }
        sql += " GROUP BY 1 ORDER BY 1";
        return db.rows(sql, params.toArray());
    }

    /** 基于 query_log 历史的引用分块统计。 */
    public Map<String, Object> chunkCitationStats(String chunkId) {
        Map<String, Object> row = db.row("SELECT COUNT(*) AS cited_count, MAX(created_at) AS last_cited_at FROM query_log WHERE cited_chunk_ids @> CAST(? AS jsonb)",
                Json.toJson(List.of(chunkId))).orElse(Map.of());
        Map<String, Object> out = new LinkedHashMap<>();
        Object count = row.get("cited_count");
        out.put("cited_count", count instanceof Number n ? n.longValue() : 0L);
        out.put("last_cited_at", row.get("last_cited_at"));
        return out;
    }

    // ---------- 反馈 ----------

    public String insertFeedback(String traceId, String actorId, String rating, String comment) {
        String id = Ids.newId();
        db.update("INSERT INTO feedback (id, trace_id, actor_id, rating, comment) VALUES (?, ?, ?, ?, ?)", id, traceId, actorId, rating, comment);
        return id;
    }

    public List<Map<String, Object>> listFeedbackByTrace(String traceId) {
        return db.rows("SELECT id, trace_id, actor_id, rating, comment, created_at FROM feedback WHERE trace_id = ? ORDER BY created_at DESC", traceId);
    }

    public long countFeedbackSince(Instant since) {
        return countFeedbackSince(since, null);
    }

    public long countFeedbackSince(Instant since, String kbId) {
        if (kbId == null || kbId.isBlank()) {
            return db.count("SELECT COUNT(*) FROM feedback WHERE created_at >= ?", Db.ts(since));
        }
        return db.count("SELECT COUNT(*) FROM feedback f JOIN query_log q ON q.trace_id = f.trace_id WHERE f.created_at >= ? AND q.kb_id = ?", Db.ts(since), kbId);
    }

    public long countNegativeFeedbackSince(Instant since) {
        return countNegativeFeedbackSince(since, null);
    }

    public long countNegativeFeedbackSince(Instant since, String kbId) {
        if (kbId == null || kbId.isBlank()) {
            return db.count("SELECT COUNT(*) FROM feedback WHERE created_at >= ? AND LOWER(rating) IN ('down','negative','bad','-1')", Db.ts(since));
        }
        return db.count("SELECT COUNT(*) FROM feedback f JOIN query_log q ON q.trace_id = f.trace_id WHERE f.created_at >= ? AND q.kb_id = ? AND LOWER(f.rating) IN ('down','negative','bad','-1')", Db.ts(since), kbId);
    }

    public Optional<String> findQueryForFeedback(String traceId) {
        return db.jdbc().sql("SELECT query FROM query_log WHERE trace_id = ?").param(traceId).query(String.class).optional();
    }

    // ---------- 会话 ----------

    public String createConversation(String kbId, String actorId) {
        String id = Ids.newId();
        db.update("INSERT INTO conversation (id, kb_id, actor_id) VALUES (?, ?, ?)", id, kbId, actorId);
        return id;
    }

    public Optional<Map<String, Object>> findConversation(String id) {
        return db.row("SELECT id, kb_id, actor_id, title, summary::text AS summary, created_at, updated_at FROM conversation WHERE id = ?", id);
    }

    public List<Map<String, Object>> listConversations(String kbId, String actorId, int limit, int offset) {
        StringBuilder sql = new StringBuilder("SELECT c.id, c.kb_id, c.actor_id, c.title, c.summary::text AS summary, c.created_at, c.updated_at, (SELECT COUNT(*) FROM conversation_message m WHERE m.conversation_id = c.id) AS message_count FROM conversation c WHERE c.actor_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(actorId);
        if (kbId != null && !kbId.isBlank()) {
            sql.append(" AND c.kb_id = ?");
            params.add(kbId);
        }
        sql.append(" ORDER BY c.updated_at DESC LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);
        return db.rows(sql.toString(), params.toArray());
    }

    public long countConversations(String kbId, String actorId) {
        if (kbId != null && !kbId.isBlank()) {
            return db.count("SELECT COUNT(*) FROM conversation WHERE actor_id = ? AND kb_id = ?", actorId, kbId);
        }
        return db.count("SELECT COUNT(*) FROM conversation WHERE actor_id = ?", actorId);
    }

    public void renameConversation(String id, String title) {
        db.update("UPDATE conversation SET title = ?, updated_at = now() WHERE id = ?", title, id);
    }

    public void setConversationTitleIfBlank(String id, String title) {
        db.update("UPDATE conversation SET title = ? WHERE id = ? AND (title IS NULL OR title = '')", title, id);
    }

    public void deleteConversation(String id) {
        db.update("DELETE FROM conversation_message WHERE conversation_id = ?", id);
        db.update("DELETE FROM conversation WHERE id = ?", id);
    }

    public void touchConversation(String id) {
        db.update("UPDATE conversation SET updated_at = now() WHERE id = ?", id);
    }

    public void updateConversationSummary(String id, Map<String, Object> summary) {
        db.update("UPDATE conversation SET summary = CAST(? AS jsonb), updated_at = now() WHERE id = ?", Json.toJson(summary), id);
    }

    public void insertMessage(String conversationId, String role, String content, List<?> citations, int tokenCount) {
        db.update("INSERT INTO conversation_message (id, conversation_id, role, content, citations_json, token_count) VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?)",
                Ids.newId(), conversationId, role, content, Json.toJson(citations == null ? List.of() : citations), tokenCount);
    }

    public int deleteMessage(String messageId) {
        return db.update("DELETE FROM conversation_message WHERE id = ?", messageId);
    }

    public List<Map<String, Object>> listMessages(String conversationId) {
        return db.rows("SELECT id, conversation_id, role, content, citations_json::text AS citations_json, token_count, created_at FROM conversation_message WHERE conversation_id = ? ORDER BY created_at, id", conversationId);
    }
}
