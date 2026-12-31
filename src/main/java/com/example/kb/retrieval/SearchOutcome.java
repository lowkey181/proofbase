package com.example.kb.retrieval;

import java.util.List;
import java.util.Map;

/** 单次请求的完整检索结果；作为 JSON 缓存，并写入 query_log 供 trace 回放。 */
public record SearchOutcome(String traceId, String kbId, String query, String intent, boolean exactMatch,
                            boolean degraded, List<String> failedPaths, List<Candidate> candidates,
                            List<ContextAssembler.AssembledItem> assembled, List<Map<String, Object>> dropped,
                            List<Map<String, Object>> stages, Map<String, Object> routing, int totalTokens,
                            String retrievalQuery, List<String> modelNames, double retrievalLatencyMs,
                            boolean cached) {

    public SearchOutcome withCached(boolean value) {
        return new SearchOutcome(traceId, kbId, query, intent, exactMatch, degraded, failedPaths, candidates, assembled,
                dropped, stages, routing, totalTokens, retrievalQuery, modelNames, retrievalLatencyMs, value);
    }

    /** 用当前请求的 traceId 重新标记缓存结果，使其 trace 可以回放（E-06、O-08）。 */
    public SearchOutcome withTraceId(String newTraceId) {
        return new SearchOutcome(newTraceId, kbId, query, intent, exactMatch, degraded, failedPaths, candidates, assembled,
                dropped, stages, routing, totalTokens, retrievalQuery, modelNames, retrievalLatencyMs, cached);
    }
}
