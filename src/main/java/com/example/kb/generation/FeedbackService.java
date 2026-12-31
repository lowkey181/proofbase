package com.example.kb.generation;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.Json;
import com.example.kb.common.KbException;
import com.example.kb.repository.EvalRepository;
import com.example.kb.repository.QueryRepository;
import com.example.kb.security.Authz;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/** V-08 反馈采集：负面反馈自动写入失败样本集。 */
@Service
public class FeedbackService {

    private final QueryRepository queryRepo;
    private final EvalRepository evalRepo;

    public FeedbackService(QueryRepository queryRepo, EvalRepository evalRepo) {
        this.queryRepo = queryRepo;
        this.evalRepo = evalRepo;
    }

    public Map<String, Object> submit(String traceId, String rating, String comment, Actor actor) {
        if (traceId == null || traceId.isBlank()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "traceId 不能为空");
        }
        if (rating == null || rating.isBlank()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "rating 不能为空");
        }
        String normalized = rating.trim().toUpperCase(Locale.ROOT);
        boolean negative = normalized.equals("DOWN") || normalized.equals("NEGATIVE") || normalized.equals("BAD") || normalized.equals("-1");
        if (!negative && !(normalized.equals("UP") || normalized.equals("POSITIVE") || normalized.equals("GOOD") || normalized.equals("1"))) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "rating 只能为 UP 或 DOWN");
        }
        Map<String, Object> log = queryRepo.findQueryLog(traceId)
                .orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "trace 不存在"));
        Object owner = log.get("actor_id");
        if (owner != null && !String.valueOf(owner).equals(actor.userId()) && !Authz.isAdmin(actor)) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN, "只能对本人的问答提交反馈");
        }
        String feedbackId = queryRepo.insertFeedback(traceId, actor.userId(), negative ? "DOWN" : "UP", comment);
        String failedSampleId = null;
        if (negative) {
            String kbId = log.get("kb_id") == null ? null : String.valueOf(log.get("kb_id"));
            String query = log.get("query") == null ? null : String.valueOf(log.get("query"));
            String answer = null;
            List<Object> citations = List.of();
            if (log.get("answer_json") != null) {
                try {
                    Map<String, Object> answerMap = Json.toMap(String.valueOf(log.get("answer_json")));
                    answer = answerMap.get("answer") == null ? null : String.valueOf(answerMap.get("answer"));
                    if (answerMap.get("citations") instanceof List<?> l) {
                        citations = new java.util.ArrayList<>(l);
                    }
                } catch (Exception ignored) {
                    // 答案保留 null
                }
            }
            failedSampleId = evalRepo.insertFailedSample(traceId, kbId, query, answer, citations,
                    comment == null || comment.isBlank() ? "negative_feedback" : comment);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("feedbackId", feedbackId);
        out.put("traceId", traceId);
        out.put("rating", negative ? "DOWN" : "UP");
        out.put("failedSampleId", failedSampleId);
        return out;
    }
}
