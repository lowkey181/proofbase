package com.example.kb.repository;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.Ids;
import com.example.kb.common.Json;
import com.example.kb.common.KbException;
import com.example.kb.domain.EvalQuestion;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** eval_question、eval_run、eval_case_result 和 failed_sample。 */
@Repository
public class EvalRepository {

    private final Db db;

    public EvalRepository(Db db) {
        this.db = db;
    }

    public String insertQuestion(EvalQuestion q) {
        String id = q.id() == null || q.id().isBlank() ? Ids.newId() : q.id();
        int rows = db.update("INSERT INTO eval_question (id, version, query, expected_chunk_ids, expected_doc_ids, expected_snippet, category, note, kb_id) "
                        + "VALUES (?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), ?, ?, ?, ?) "
                        + "ON CONFLICT (id) DO UPDATE SET version = EXCLUDED.version, query = EXCLUDED.query, "
                        + "expected_chunk_ids = EXCLUDED.expected_chunk_ids, expected_doc_ids = EXCLUDED.expected_doc_ids, "
                        + "expected_snippet = EXCLUDED.expected_snippet, category = EXCLUDED.category, note = EXCLUDED.note, "
                        + "kb_id = EXCLUDED.kb_id "
                        + "WHERE eval_question.kb_id IS NOT DISTINCT FROM EXCLUDED.kb_id",
                id, q.version() == null ? "v1" : q.version(), q.query(), Json.toJson(q.expectedChunkIds() == null ? List.of() : q.expectedChunkIds()),
                Json.toJson(q.expectedDocIds() == null ? List.of() : q.expectedDocIds()), q.expectedSnippet(),
                q.category() == null ? "SEMANTIC" : q.category(), q.note(), q.kbId());
        if (rows == 0) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "评测题归属冲突，无法覆盖已有题目: " + id);
        }
        return id;
    }

    public Optional<EvalQuestion> findQuestion(String id) {
        return db.one("SELECT * FROM eval_question WHERE id = ?", this::mapQuestion, id);
    }

    private EvalQuestion mapQuestion(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new EvalQuestion(rs.getString("id"), rs.getString("version"), rs.getString("query"),
                Json.toStringList(rs.getString("expected_chunk_ids")), Json.toStringList(rs.getString("expected_doc_ids")),
                rs.getString("expected_snippet"), rs.getString("category"), rs.getString("note"), rs.getString("kb_id"));
    }

    public int deleteQuestion(String id) {
        return db.update("DELETE FROM eval_question WHERE id = ?", id);
    }

    public List<EvalQuestion> listQuestions(String version, int limit, int offset) {
        List<Object> params = new ArrayList<>();
        String sql = questionQuery(version, params, true);
        params.add(limit);
        params.add(offset);
        return db.query(sql + " LIMIT ? OFFSET ?", this::mapQuestion, params.toArray());
    }

    public long countQuestions(String version) {
        List<Object> params = new ArrayList<>();
        String sql = questionQuery(version, params, false);
        return db.count(sql, params.toArray());
    }

    /** 某个知识库自己的问题（可按版本过滤）。 */
    public List<EvalQuestion> listQuestionsByKb(String kbId, String version, int limit, int offset) {
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT * FROM eval_question WHERE kb_id = ?");
        params.add(kbId);
        if (version != null && !version.isBlank()) {
            sql.append(" AND version = ?");
            params.add(version);
        }
        sql.append(" ORDER BY id LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);
        return db.query(sql.toString(), this::mapQuestion, params.toArray());
    }

    public long countQuestionsByKb(String kbId, String version) {
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM eval_question WHERE kb_id = ?");
        params.add(kbId);
        if (version != null && !version.isBlank()) {
            sql.append(" AND version = ?");
            params.add(version);
        }
        return db.count(sql.toString(), params.toArray());
    }

    /** 全局语料库问题（kb_id IS NULL），为示例语料初始化一次。 */
    public List<EvalQuestion> listGlobalQuestions(String version, int limit, int offset) {
        List<Object> params = new ArrayList<>();
        String sql = globalQuestionQuery(version, params, true);
        params.add(limit);
        params.add(offset);
        return db.query(sql + " LIMIT ? OFFSET ?", this::mapQuestion, params.toArray());
    }

    public long countGlobalQuestions(String version) {
        List<Object> params = new ArrayList<>();
        String sql = globalQuestionQuery(version, params, false);
        return db.count(sql, params.toArray());
    }

    private String questionQuery(String version, List<Object> params, boolean select) {
        StringBuilder sb = new StringBuilder(select ? "SELECT * FROM eval_question WHERE 1 = 1" : "SELECT COUNT(*) FROM eval_question WHERE 1 = 1");
        if (version != null && !version.isBlank()) {
            sb.append(" AND version = ?");
            params.add(version);
        }
        if (select) {
            sb.append(" ORDER BY id");
        }
        return sb.toString();
    }

    private String globalQuestionQuery(String version, List<Object> params, boolean select) {
        StringBuilder sb = new StringBuilder(select ? "SELECT * FROM eval_question WHERE kb_id IS NULL" : "SELECT COUNT(*) FROM eval_question WHERE kb_id IS NULL");
        if (version != null && !version.isBlank()) {
            sb.append(" AND version = ?");
            params.add(version);
        }
        if (select) {
            sb.append(" ORDER BY id");
        }
        return sb.toString();
    }

    // ---------- 运行记录 ----------

    public void insertRun(String id, String kbId, String snapshotId, String version, String evalSetVersion,
                          String gitCommit, String baselineRunId) {
        db.update("INSERT INTO eval_run (id, kb_id, snapshot_id, version, eval_set_version, git_commit, baseline_run_id, status) VALUES (?, ?, ?, ?, ?, ?, ?, 'RUNNING')",
                id, kbId, snapshotId, version, evalSetVersion, gitCommit, baselineRunId);
    }

    public void finishRun(String id, String status, Map<String, Object> metrics) {
        db.update("UPDATE eval_run SET status = ?, metrics_json = CAST(? AS jsonb), finished_at = now() WHERE id = ?",
                status, Json.toJson(metrics == null ? Map.of() : metrics), id);
    }

    public Optional<Map<String, Object>> findRun(String id) {
        return db.row("SELECT id, kb_id, snapshot_id, version, eval_set_version, git_commit, baseline_run_id, status, metrics_json::text AS metrics_json, created_at, finished_at FROM eval_run WHERE id = ?", id);
    }

    public List<Map<String, Object>> listRuns(int limit, int offset) {
        return db.rows("SELECT id, kb_id, snapshot_id, version, eval_set_version, git_commit, baseline_run_id, status, metrics_json::text AS metrics_json, created_at, finished_at FROM eval_run ORDER BY created_at DESC LIMIT ? OFFSET ?", limit, offset);
    }

    public long countRuns() {
        return db.count("SELECT COUNT(*) FROM eval_run");
    }

    public List<Map<String, Object>> listRunsByKb(String kbId, int limit, int offset) {
        if (kbId == null || kbId.isBlank()) {
            return listRuns(limit, offset);
        }
        return db.rows("SELECT id, kb_id, snapshot_id, version, eval_set_version, git_commit, baseline_run_id, status, metrics_json::text AS metrics_json, created_at, finished_at FROM eval_run WHERE kb_id = ? ORDER BY created_at DESC LIMIT ? OFFSET ?", kbId, limit, offset);
    }

    public long countRunsByKb(String kbId) {
        if (kbId == null || kbId.isBlank()) {
            return countRuns();
        }
        return db.count("SELECT COUNT(*) FROM eval_run WHERE kb_id = ?", kbId);
    }

    public Optional<Map<String, Object>> findLatestRunBySnapshot(String snapshotId) {
        return db.row("SELECT id, kb_id, snapshot_id, version, eval_set_version, git_commit, baseline_run_id, status, metrics_json::text AS metrics_json, created_at, finished_at FROM eval_run WHERE snapshot_id = ? ORDER BY created_at DESC LIMIT 1", snapshotId);
    }

    public void insertCaseResult(String id, String runId, String questionId, String traceId, Boolean hit, Integer rank,
                                 Double recallAtK, Boolean answerCorrect, Double faithfulness, Double citationAccuracy,
                                 Double latencyMs, Integer tokens, Double cost, Boolean autoCorrect, String detailJson) {
        db.update("INSERT INTO eval_case_result (id, run_id, question_id, trace_id, hit, rank, recall_at_k, answer_correct, faithfulness, citation_accuracy, latency_ms, tokens, cost, auto_correct, detail) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))",
                id, runId, questionId, traceId, hit, rank, recallAtK, answerCorrect, faithfulness, citationAccuracy,
                latencyMs, tokens, cost, autoCorrect, detailJson);
    }

    public List<Map<String, Object>> listCaseResults(String runId) {
        return db.rows("SELECT id, run_id, question_id, trace_id, hit, rank, recall_at_k, answer_correct, faithfulness, citation_accuracy, latency_ms, tokens, cost, auto_correct, human_verdict, human_answer_correct, human_citation_correct, human_reviewer, human_comment, human_reviewed_at, detail::text AS detail FROM eval_case_result WHERE run_id = ? ORDER BY question_id", runId);
    }

    public int updateHumanVerdict(String runId, String questionId, String verdict) {
        return db.update("UPDATE eval_case_result SET human_verdict = ? WHERE run_id = ? AND question_id = ?", verdict, runId, questionId);
    }

    public int updateHumanReview(String runId, String questionId, String verdict, Boolean answerCorrect,
                                 Boolean citationCorrect, String reviewer, String comment) {
        return db.update("UPDATE eval_case_result SET human_verdict = ?, human_answer_correct = ?, human_citation_correct = ?, "
                        + "human_reviewer = ?, human_comment = ?, human_reviewed_at = now() WHERE run_id = ? AND question_id = ?",
                verdict, answerCorrect, citationCorrect, reviewer, comment, runId, questionId);
    }

    public Optional<Map<String, Object>> findLatestSucceededRun(String kbId) {
        String base = "SELECT r.id, r.kb_id, r.snapshot_id, r.version, r.eval_set_version, r.git_commit, r.baseline_run_id, r.status, r.metrics_json::text AS metrics_json, r.created_at, r.finished_at FROM eval_run r JOIN snapshot s ON s.id = r.snapshot_id WHERE r.status = 'SUCCEEDED' AND r.metrics_json IS NOT NULL AND s.status <> 'PURGED'";
        if (kbId == null || kbId.isBlank()) {
            return db.row(base + " ORDER BY r.created_at DESC LIMIT 1");
        }
        return db.row(base + " AND r.kb_id = ? ORDER BY r.created_at DESC LIMIT 1", kbId);
    }

    /** 最近一次成功、自身门禁通过且快照仍存在的运行（首选的回归基线）。 */
    public Optional<Map<String, Object>> findLatestGatePassedRun(String kbId) {
        String base = "SELECT r.id, r.kb_id, r.snapshot_id, r.version, r.eval_set_version, r.git_commit, r.baseline_run_id, r.status, r.metrics_json::text AS metrics_json, r.created_at, r.finished_at FROM eval_run r JOIN snapshot s ON s.id = r.snapshot_id WHERE r.status = 'SUCCEEDED' AND r.metrics_json IS NOT NULL AND s.status <> 'PURGED' AND COALESCE((r.metrics_json->'gate'->>'passed')::boolean, false) = true";
        if (kbId == null || kbId.isBlank()) {
            return db.row(base + " ORDER BY r.created_at DESC LIMIT 1");
        }
        return db.row(base + " AND r.kb_id = ? ORDER BY r.created_at DESC LIMIT 1", kbId);
    }

    // ---------- 失败样本 ----------

    public String insertFailedSample(String traceId, String kbId, String query, String answer, List<?> citations, String reason) {
        String id = Ids.newId();
        db.update("INSERT INTO failed_sample (id, trace_id, kb_id, query, answer, citations_json, reason) VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), ?)",
                id, traceId, kbId, query, answer, Json.toJson(citations == null ? List.of() : citations), reason);
        return id;
    }

    public Optional<Map<String, Object>> findFailedSample(String id) {
        return db.row("SELECT id, trace_id, kb_id, query, answer, citations_json::text AS citations_json, reason, created_at, promoted_question_id FROM failed_sample WHERE id = ?", id);
    }

    public List<Map<String, Object>> listFailedSamples(int limit, int offset) {
        return listFailedSamples(limit, offset, null);
    }

    public List<Map<String, Object>> listFailedSamples(int limit, int offset, String kbId) {
        if (kbId == null || kbId.isBlank()) {
            return db.rows("SELECT id, trace_id, kb_id, query, answer, citations_json::text AS citations_json, reason, created_at, promoted_question_id FROM failed_sample ORDER BY created_at DESC LIMIT ? OFFSET ?", limit, offset);
        }
        return db.rows("SELECT id, trace_id, kb_id, query, answer, citations_json::text AS citations_json, reason, created_at, promoted_question_id FROM failed_sample WHERE kb_id = ? ORDER BY created_at DESC LIMIT ? OFFSET ?", kbId, limit, offset);
    }

    public long countFailedSamples() {
        return countFailedSamples(null);
    }

    public long countFailedSamples(String kbId) {
        if (kbId == null || kbId.isBlank()) {
            return db.count("SELECT COUNT(*) FROM failed_sample");
        }
        return db.count("SELECT COUNT(*) FROM failed_sample WHERE kb_id = ?", kbId);
    }

    public int markSamplePromoted(String id, String questionId) {
        return db.update("UPDATE failed_sample SET promoted_question_id = ? WHERE id = ? AND promoted_question_id IS NULL", questionId, id);
    }

    public List<Map<String, Object>> listUnpromotedSamples() {
        return listUnpromotedSamples(null);
    }

    public List<Map<String, Object>> listUnpromotedSamples(List<String> ids) {
        String base = "SELECT f.id, f.trace_id, COALESCE(f.kb_id, q.kb_id) AS kb_id, f.query, f.answer, f.citations_json::text AS citations_json, f.reason, f.created_at "
                + "FROM failed_sample f LEFT JOIN query_log q ON q.trace_id = f.trace_id WHERE f.promoted_question_id IS NULL";
        if (ids == null || ids.isEmpty()) {
            return db.rows(base + " ORDER BY f.created_at");
        }
        String ph = String.join(",", ids.stream().map(x -> "?").toList());
        List<Object> params = new ArrayList<>(ids);
        return db.rows(base + " AND f.id IN (" + ph + ") ORDER BY f.created_at", params.toArray());
    }
}
