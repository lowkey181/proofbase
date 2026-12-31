package com.example.kb.observability;

import com.example.kb.config.KbProperties;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.OpsRepository;
import com.example.kb.repository.OutboxRepository;
import com.example.kb.repository.QueryRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 注册规范 11.5 的指标：index_lag_seconds、source_to_queue_lag_seconds、queue_to_index_lag_seconds、
 * dlq_size、stale_docs_count、index_success_rate、partial_index_count、acl_mismatch_count、
 * retrieval_hit_rate_at_k（tag k）、citation_accuracy 和 negative_feedback_rate。
 * 分母为 0 的比率返回 NaN，不编造数值。
 */
@Component
public class MetricsRegistrar {

    private final MetricsService metrics;
    private final OutboxRepository outboxRepo;
    private final CatalogRepository catalog;
    private final ContentRepository content;
    private final OpsRepository ops;
    private final QueryRepository queryRepo;
    private final KbProperties props;

    public MetricsRegistrar(MetricsService metrics, OutboxRepository outboxRepo, CatalogRepository catalog,
                            ContentRepository content, OpsRepository ops, QueryRepository queryRepo, KbProperties props) {
        this.metrics = metrics;
        this.outboxRepo = outboxRepo;
        this.catalog = catalog;
        this.content = content;
        this.ops = ops;
        this.queryRepo = queryRepo;
        this.props = props;
    }

    @PostConstruct
    public void register() {
        MeterRegistry registry = metrics.registry();
        Gauge.builder("index_lag_seconds", this, MetricsRegistrar::indexLag).register(registry);
        Gauge.builder("source_to_queue_lag_seconds", this, MetricsRegistrar::sourceToQueueLag).register(registry);
        Gauge.builder("queue_to_index_lag_seconds", this, MetricsRegistrar::queueToIndexLag).register(registry);
        Gauge.builder("dlq_size", this, MetricsRegistrar::dlqSize).register(registry);
        Gauge.builder("stale_docs_count", this, MetricsRegistrar::staleDocsCount).register(registry);
        Gauge.builder("index_success_rate", this, MetricsRegistrar::indexSuccessRate).register(registry);
        Gauge.builder("partial_index_count", this, MetricsRegistrar::partialIndexCount).register(registry);
        Gauge.builder("acl_mismatch_count", this, MetricsRegistrar::aclMismatchCount).register(registry);
        Gauge.builder("retrieval_hit_rate_at_k", this, MetricsRegistrar::retrievalHitRate)
                .tag("k", String.valueOf(props.getEval().getK())).register(registry);
        Gauge.builder("citation_accuracy", this, MetricsRegistrar::citationAccuracy).register(registry);
        Gauge.builder("negative_feedback_rate", this, MetricsRegistrar::negativeFeedbackRate).register(registry);
        // O-01/O-02/O-07：预先注册直方图，保证抓取端点在第一次观测前就能暴露这些指标
        io.micrometer.core.instrument.Timer.builder("answer_latency_seconds").publishPercentileHistogram().register(registry);
        io.micrometer.core.instrument.Timer.builder("first_token_seconds").publishPercentileHistogram().register(registry);
        for (String stage : java.util.List.of("rewrite", "bm25", "dense", "graph", "fusion", "rerank", "assemble")) {
            io.micrometer.core.instrument.Timer.builder("retrieval_stage_duration_seconds").tag("stage", stage)
                    .publishPercentileHistogram().register(registry);
        }
    }

    /** 最老的待处理 outbox 积压时长；没有排队时为 0（没流量时不会一直增长）。 */
    double indexLag() {
        try {
            Optional<Instant> oldest = outboxRepo.oldestPendingCreatedAt();
            if (oldest.isEmpty()) {
                return 0.0;
            }
            double createdAge = Math.max(0.0, Duration.between(oldest.get(), Instant.now()).toMillis() / 1000.0);
            double retryAge = outboxRepo.oldestRetriedPendingUpdatedAt()
                    .map(t -> Math.max(0.0, Duration.between(t, Instant.now()).toMillis() / 1000.0)).orElse(0.0);
            return Math.max(createdAge, retryAge);
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    /** 最老的待处理事件从入队到现在的时长（source -> queue）。 */
    double sourceToQueueLag() {
        try {
            Optional<Instant> oldest = outboxRepo.oldestPendingCreatedAt();
            return oldest.map(t -> Math.max(0.0, Duration.between(t, Instant.now()).toMillis() / 1000.0)).orElse(0.0);
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    /** 已至少失败过一次的事件的 queue -> index 等待时长；没有重试中的事件时为 0。 */
    double queueToIndexLag() {
        try {
            Optional<Instant> oldestRetried = outboxRepo.oldestRetriedPendingUpdatedAt();
            return oldestRetried.map(t -> Math.max(0.0, Duration.between(t, Instant.now()).toMillis() / 1000.0)).orElse(0.0);
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    double dlqSize() {
        try {
            return outboxRepo.unresolvedDlqCount();
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    double staleDocsCount() {
        try {
            Instant threshold = Instant.now().minus(props.getIngest().getStaleThreshold());
            return catalog.countStaleDocuments(threshold);
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    double indexSuccessRate() {
        return metrics.indexSuccessRate5m();
    }

    double partialIndexCount() {
        try {
            return ops.countOpenPartialDiffs();
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    double aclMismatchCount() {
        try {
            return content.countAclMismatch();
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    double retrievalHitRate() {
        try {
            Instant since = Instant.now().minus(Duration.ofMinutes(5));
            long total = queryRepo.countQueriesSince(since);
            if (total == 0) {
                return Double.NaN;
            }
            return (double) queryRepo.countHitQueriesSince(since) / total;
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    double citationAccuracy() {
        try {
            // O-02：用最近一次有结论的评测运行（真实正确引用数 / 总引用数）。旧的
            // 人工判定子集停留在最后一次人工评审的用例上，再也不会变化。
            return queryRepo.latestCitationAccuracy(null).orElse(Double.NaN);
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    double negativeFeedbackRate() {
        try {
            Instant since = Instant.now().minus(Duration.ofHours(1));
            long total = queryRepo.countFeedbackSince(since);
            if (total == 0) {
                return Double.NaN;
            }
            return (double) queryRepo.countNegativeFeedbackSince(since) / total;
        } catch (Exception e) {
            return Double.NaN;
        }
    }
}
