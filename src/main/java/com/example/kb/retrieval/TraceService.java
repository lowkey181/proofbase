package com.example.kb.retrieval;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.Json;
import com.example.kb.common.KbException;
import com.example.kb.common.TraceContext;
import com.example.kb.repository.QueryRepository;
import com.example.kb.security.AclService;
import com.example.kb.security.Authz;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** R-10 trace 持久化与回放：query_log 保存某个 traceId 的各阶段、上下文组装、prompt 和答案。 */
@Service
public class TraceService {

    private final QueryRepository queryRepo;
    private final com.example.kb.observability.TracingService tracing;
    private final AclService aclService;

    public TraceService(QueryRepository queryRepo, com.example.kb.observability.TracingService tracing,
                        AclService aclService) {
        this.queryRepo = queryRepo;
        this.tracing = tracing;
        this.aclService = aclService;
    }

    /** trace 数据包含 prompt、证据和答案：只有提问者本人或管理员能查看。 */
    private Map<String, Object> requireTrace(String traceId, Actor actor) {
        Map<String, Object> row = queryRepo.findQueryLog(traceId)
                .orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "trace 不存在"));
        boolean allowed = Authz.isAdmin(actor)
                || (row.get("actor_id") != null && String.valueOf(row.get("actor_id")).equals(actor.userId()));
        if (!allowed) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN, "无权查看该问答轨迹");
        }
        return row;
    }

    public void saveRetrieval(SearchOutcome outcome, String actorId) {
        Map<String, Object> stagesDoc = new LinkedHashMap<>();
        stagesDoc.put("stages", outcome.stages());
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("items", outcome.assembled());
        context.put("dropped", outcome.dropped());
        context.put("totalTokens", outcome.totalTokens());
        stagesDoc.put("context", context);
        stagesDoc.put("routing", outcome.routing());
        stagesDoc.put("failedPaths", outcome.failedPaths());
        stagesDoc.put("retrievalQuery", outcome.retrievalQuery());
        List<String> cited = new ArrayList<>();
        if (outcome.assembled() != null) {
            for (ContextAssembler.AssembledItem item : outcome.assembled()) {
                cited.add(item.chunkId());
            }
        }
        Map<String, Object> routing = outcome.routing() == null ? Map.of() : outcome.routing();
        boolean grayHit = Boolean.TRUE.equals(routing.get("grayHit"));
        boolean dualRun = Boolean.TRUE.equals(routing.get("dualRun"));
        String deploymentId = null;
        if (grayHit || dualRun) {
            deploymentId = routing.get("grayDeploymentId") == null ? null : String.valueOf(routing.get("grayDeploymentId"));
        }
        if (deploymentId == null && routing.get("activeDeploymentId") != null) {
            deploymentId = String.valueOf(routing.get("activeDeploymentId"));
        }
        String snapshotId = routing.get("primarySnapshotId") == null ? null : String.valueOf(routing.get("primarySnapshotId"));
        queryRepo.upsertQueryLog(outcome.traceId(), outcome.kbId(), actorId, outcome.query(), outcome.intent(), stagesDoc,
                null, cited, outcome.modelNames(), 0, 0, 0.0, outcome.retrievalLatencyMs(), null, outcome.degraded(),
                outcome.exactMatch(), deploymentId, snapshotId, grayHit, dualRun, routing);
        tracing.exportRetrieval(outcome.kbId(), outcome.traceId(), outcome.stages(), outcome.degraded(), outcome.exactMatch());
    }

    public void savePrompt(String traceId, String systemPrompt, String userPrompt) {
        Map<String, Object> prompt = new LinkedHashMap<>();
        prompt.put("system", systemPrompt);
        prompt.put("user", userPrompt);
        queryRepo.updateQueryPrompt(traceId, prompt);
    }

    public void saveAnswer(String traceId, Map<String, Object> answer, List<String> citedChunkIds, List<String> modelNames,
                           int promptTokens, int completionTokens, double cost, double latencyMs, Double firstTokenMs,
                           boolean degraded, boolean exactMatch) {
        queryRepo.updateQueryAnswer(traceId, answer, citedChunkIds, modelNames, promptTokens, completionTokens, cost,
                latencyMs, firstTokenMs, degraded, exactMatch);
        tracing.exportAnswer(traceId, latencyMs, promptTokens, completionTokens, cost, degraded, exactMatch);
    }

    public Map<String, Object> replay(String traceId, Actor actor) {
        Map<String, Object> row = requireTrace(traceId, actor);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("traceId", row.get("trace_id"));
        out.put("kbId", row.get("kb_id"));
        out.put("actorId", row.get("actor_id"));
        out.put("query", row.get("query"));
        out.put("intent", row.get("intent"));
        out.put("stages", parseJson(row.get("stages_json")));
        out.put("prompt", parseJson(row.get("prompt_json")));
        out.put("answer", parseJson(row.get("answer_json")));
        out.put("citedChunkIds", parseJson(row.get("cited_chunk_ids")));
        out.put("modelNames", parseJson(row.get("model_names")));
        out.put("promptTokens", row.get("prompt_tokens"));
        out.put("completionTokens", row.get("completion_tokens"));
        out.put("cost", row.get("cost"));
        out.put("latencyMs", row.get("latency_ms"));
        out.put("firstTokenMs", row.get("first_token_ms"));
        out.put("degraded", row.get("degraded"));
        out.put("exactMatch", row.get("exact_match"));
        out.put("createdAt", row.get("created_at"));
        return out;
    }

    public Map<String, Object> context(String traceId, Actor actor) {
        Map<String, Object> row = requireTrace(traceId, actor);
        Object stages = parseJson(row.get("stages_json"));
        if (stages instanceof Map<?, ?> m && m.get("context") instanceof Map<?, ?> ctx) {
            Map<String, Object> out = new LinkedHashMap<>();
            ctx.forEach((k, v) -> out.put(String.valueOf(k), v));
            return out;
        }
        return Map.of("items", List.of(), "dropped", List.of(), "totalTokens", 0);
    }

    public Map<String, Object> prompt(String traceId, Actor actor) {
        Map<String, Object> row = requireTrace(traceId, actor);
        Object prompt = parseJson(row.get("prompt_json"));
        if (prompt instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            m.forEach((k, v) -> out.put(String.valueOf(k), v));
            return out;
        }
        return Map.of();
    }

    public Optional<Map<String, Object>> rawLog(String traceId) {
        return queryRepo.findQueryLog(traceId);
    }

    private Object parseJson(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof String s) {
            if (s.isBlank()) {
                return null;
            }
            try {
                return Json.mapper().readValue(s, Object.class);
            } catch (Exception e) {
                return s;
            }
        }
        return raw;
    }

    public static String currentTraceId() {
        return TraceContext.traceId();
    }
}
