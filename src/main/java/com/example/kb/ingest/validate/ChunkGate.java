package com.example.kb.ingest.validate;

import com.example.kb.chunk.ChunkDraft;
import com.example.kb.chunk.ChunkParams;
import com.example.kb.observability.MetricsService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * D-07 分块校验 / C-06：空分块、超长分块和“能独立看懂”启发式判断。
 * 每种失败都有自己的原因，方便指标和审核载荷区分。
 */
@Component
public class ChunkGate {

    private static final Set<String> DANGLING_ENDINGS = Set.of(",", "，", "、", "和", "及", "以及", "或者", "或", "但是", "但", "并且", "而", "与", ":", "：");
    private static final Set<String> DANGLING_STARTS = Set.of("。", "，", ",", "、", "）", ")", "；", ";", "：", ":");

    private final MetricsService metrics;

    public ChunkGate(MetricsService metrics) {
        this.metrics = metrics;
    }

    public record GateResult(boolean passed, String reason, List<String> problems, Map<String, Object> metrics) {
    }

    public GateResult validate(List<ChunkDraft> drafts, ChunkParams params) {
        List<String> problems = new ArrayList<>();
        if (drafts == null || drafts.isEmpty()) {
            metrics.gateFailure("chunk", "empty_result");
            return new GateResult(false, "EMPTY_RESULT", List.of("chunk list is empty"), Map.of("count", 0));
        }
        String reason = null;
        for (ChunkDraft d : drafts) {
            String c = d.content() == null ? "" : d.content().trim();
            if (c.isEmpty()) {
                problems.add("EMPTY_CHUNK@" + d.ordinal());
                if (reason == null) {
                    reason = "EMPTY_CHUNK";
                }
            } else if (d.tokenCount() > params.maxTokens()) {
                problems.add("OVERSIZED_CHUNK@" + d.ordinal() + ":" + d.tokenCount());
                if (reason == null) {
                    reason = "OVERSIZED_CHUNK";
                }
            } else if (!isStandalone(c, params.minChars())) {
                problems.add("NOT_STANDALONE@" + d.ordinal());
                if (reason == null) {
                    reason = "NOT_STANDALONE";
                }
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("count", drafts.size());
        m.put("problems", problems.size());
        if (reason != null) {
            metrics.gateFailure("chunk", reason.toLowerCase());
            return new GateResult(false, reason, problems, m);
        }
        return new GateResult(true, null, List.of(), m);
    }

    public boolean isStandalone(String content, int minChars) {
        String c = content.trim();
        if (c.length() < Math.max(2, minChars)) {
            return false;
        }
        int meaningful = 0;
        for (int i = 0; i < c.length(); i++) {
            char ch = c.charAt(i);
            if (Character.isLetterOrDigit(ch)) {
                meaningful++;
            }
        }
        if (meaningful < 2) {
            return false;
        }
        String last = c.substring(c.length() - 1);
        String first = c.substring(0, 1);
        if (DANGLING_ENDINGS.contains(last) || DANGLING_STARTS.contains(first)) {
            return false;
        }
        return true;
    }
}
