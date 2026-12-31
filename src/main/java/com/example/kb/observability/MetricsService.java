package com.example.kb.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;

/** 指标注册的统一入口；名称遵循规范 11.5（Prometheus 渲染计数器时会加 _total）。 */
@Service
public class MetricsService {

    public static final String GATE_FAILURES = "kb_gate_failures";
    public static final String MODEL_CALLS = "kb_model_calls";
    public static final String EMBEDDING_CALLS = "kb_embedding_calls";
    public static final String EMBEDDING_BATCHES = "kb_embedding_batches";
    public static final String FORMAT_RETRIES = "generation_format_retries";
    public static final String INDEX_WRITE_ATTEMPTS = "index_write_attempts";
    public static final String INDEX_WRITE_SUCCESS = "index_write_success";
    public static final String FAILED_UPDATES = "failed_updates";
    public static final String CACHE_HITS = "kb_cache_hits";
    public static final String CACHE_MISSES = "kb_cache_misses";
    public static final String CACHE_FALLBACK = "kb_cache_fallback";

    private final MeterRegistry registry;
    private final java.util.Deque<long[]> indexWrites = new java.util.ArrayDeque<>();

    public MetricsService(MeterRegistry registry) {
        this.registry = registry;
    }

    /** 记录一次索引写入尝试，供 5 分钟的 index_success_rate 指标使用。 */
    public synchronized void recordIndexWrite(boolean success) {
        indexWrites.addLast(new long[]{System.currentTimeMillis(), success ? 1 : 0});
        pruneIndexWrites();
    }

    public synchronized double indexSuccessRate5m() {
        pruneIndexWrites();
        if (indexWrites.isEmpty()) {
            return Double.NaN;
        }
        long success = 0;
        for (long[] w : indexWrites) {
            success += w[1];
        }
        return (double) success / indexWrites.size();
    }

    private void pruneIndexWrites() {
        long cutoff = System.currentTimeMillis() - 300_000L;
        while (!indexWrites.isEmpty() && indexWrites.peekFirst()[0] < cutoff) {
            indexWrites.removeFirst();
        }
    }

    public MeterRegistry registry() {
        return registry;
    }

    public Counter counter(String name, String... tags) {
        return Counter.builder(name).tags(tags).register(registry);
    }

    public void increment(String name, String... tags) {
        counter(name, tags).increment();
    }

    public void gateFailure(String gate, String reason) {
        counter(GATE_FAILURES, "gate", gate, "reason", reason).increment();
    }

    public void recordModelCall(String kind, String model, boolean success, Duration latency, int promptTokens,
                                int completionTokens, double cost) {
        counter(MODEL_CALLS, "kind", kind, "model", model, "success", String.valueOf(success)).increment();
        Timer.builder("kb_model_call_seconds").tags("kind", kind, "model", model).register(registry).record(latency);
        counter("kb_model_tokens", "kind", kind, "model", model, "type", "prompt").increment(promptTokens);
        counter("kb_model_tokens", "kind", kind, "model", model, "type", "completion").increment(completionTokens);
        counter("kb_model_cost", "kind", kind, "model", model).increment(cost);
    }

    public void recordStage(String stage, Duration duration) {
        Timer.builder("retrieval_stage_duration_seconds").tag("stage", stage).publishPercentileHistogram().register(registry).record(duration);
    }

    public void recordAnswerLatency(Duration duration) {
        Timer.builder("answer_latency_seconds").publishPercentileHistogram().register(registry).record(duration);
    }

    public void recordFirstToken(Duration duration) {
        Timer.builder("first_token_seconds").publishPercentileHistogram().register(registry).record(duration);
    }

    public Gauge gauge(String name, String[] tags, Supplier<Number> supplier) {
        return Gauge.builder(name, supplier).tags(tags).register(registry);
    }
}
