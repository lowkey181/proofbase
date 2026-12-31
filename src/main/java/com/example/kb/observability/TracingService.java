package com.example.kb.observability;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * O-03：兼容 OpenTelemetry 的 span 导出，覆盖检索各阶段和答案生成。
 * span 通过 Micrometer Tracing（桥接到 OpenTelemetry）创建；没有配置 Tracer bean 时什么都不做。
 */
@Service
public class TracingService {

    private static final Logger log = LoggerFactory.getLogger(TracingService.class);

    private final Tracer tracer;

    public TracingService(ObjectProvider<Tracer> tracerProvider) {
        this.tracer = tracerProvider.getIfAvailable();
    }

    public boolean enabled() {
        return tracer != null;
    }

    public void exportRetrieval(String kbId, String traceId, List<Map<String, Object>> stages,
                                boolean degraded, boolean exactMatch) {
        if (tracer == null) {
            return;
        }
        try {
            Span root = tracer.nextSpan().name("kb.retrieval")
                    .tag("kb.id", str(kbId)).tag("kb.trace_id", str(traceId))
                    .tag("kb.degraded", degraded).tag("kb.exact_match", exactMatch).start();
            if (stages != null) {
                for (Map<String, Object> stage : stages) {
                    String stageName = str(stage.get("stage"));
                    Span child = tracer.nextSpan(root).name("kb.retrieval." + (stageName == null ? "unknown" : stageName))
                            .tag("kb.stage", stageName == null ? "unknown" : stageName)
                            .tag("kb.trace_id", str(traceId))
                            .start();
                    putTag(child, "kb.stage.duration_ms", stage.get("durationMs"));
                    putTag(child, "kb.stage.candidates", stage.get("candidates"));
                    putTag(child, "kb.stage.degraded", stage.get("degraded"));
                    if (stage.get("error") != null) {
                        child.tag("kb.stage.error", truncate(str(stage.get("error")), 200));
                    }
                    child.end();
                }
            }
            root.end();
        } catch (Exception e) {
            log.debug("tracing span export skipped: {}", e.getMessage());
        }
    }

    public void exportAnswer(String traceId, double latencyMs, int promptTokens, int completionTokens, double cost,
                             boolean degraded, boolean exactMatch) {
        if (tracer == null) {
            return;
        }
        try {
            Span span = tracer.nextSpan().name("kb.answer")
                    .tag("kb.trace_id", str(traceId))
                    .tag("kb.latency_ms", latencyMs)
                    .tag("kb.prompt_tokens", (long) promptTokens)
                    .tag("kb.completion_tokens", (long) completionTokens)
                    .tag("kb.cost", cost)
                    .tag("kb.degraded", degraded)
                    .tag("kb.exact_match", exactMatch)
                    .start();
            span.end();
        } catch (Exception e) {
            log.debug("tracing answer span skipped: {}", e.getMessage());
        }
    }

    private static void putTag(Span span, String key, Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof Number n) {
            span.tag(key, n.doubleValue());
        } else if (value instanceof Boolean b) {
            span.tag(key, b);
        } else {
            span.tag(key, truncate(String.valueOf(value), 200));
        }
    }

    private static String truncate(String s, int max) {
        return s == null ? "" : (s.length() <= max ? s : s.substring(0, max));
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
