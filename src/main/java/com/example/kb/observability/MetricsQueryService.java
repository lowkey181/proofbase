package com.example.kb.observability;

import com.example.kb.config.KbProperties;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.OpsRepository;
import com.example.kb.repository.OutboxRepository;
import com.example.kb.repository.QueryRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** 运维看板用的聚合指标汇总和时间序列（补充 /actuator/prometheus）。 */
@Service
public class MetricsQueryService {

    private static final List<String> METRICS = List.of("queries", "latencyMs", "hitRate", "feedback", "negativeFeedback");

    private final QueryRepository queryRepo;
    private final OutboxRepository outboxRepo;
    private final CatalogRepository catalog;
    private final ContentRepository content;
    private final OpsRepository ops;
    private final MetricsService metrics;
    private final KbProperties props;

    public MetricsQueryService(QueryRepository queryRepo, OutboxRepository outboxRepo, CatalogRepository catalog,
                               ContentRepository content, OpsRepository ops, MetricsService metrics, KbProperties props) {
        this.queryRepo = queryRepo;
        this.outboxRepo = outboxRepo;
        this.catalog = catalog;
        this.content = content;
        this.ops = ops;
        this.metrics = metrics;
        this.props = props;
    }

    public Map<String, Object> summary(String kbId) {
        Instant now = Instant.now();
        Instant fiveMin = now.minus(Duration.ofMinutes(5));
        Instant hour = now.minus(Duration.ofHours(1));
        Instant week = now.minus(Duration.ofDays(7));
        long queries = queryRepo.countQueriesSince(fiveMin, kbId);
        long hits = queryRepo.countHitQueriesSince(fiveMin, kbId);
        long feedback = queryRepo.countFeedbackSince(hour, kbId);
        long negative = queryRepo.countNegativeFeedbackSince(hour, kbId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generatedAt", now);
        out.put("kbId", kbId);
        Map<String, Object> qa = new LinkedHashMap<>();
        qa.put("queriesLast5m", queries);
        qa.put("retrievalHitRate", rate(hits, queries));
        qa.put("avgLatencyMs", queryRepo.avgLatencySince(fiveMin, kbId).orElse(null));
        Map<String, Object> citationSample = queryRepo.latestCitationAccuracySample(kbId).orElse(null);
        if (citationSample != null) {
            double num = citationSample.get("num") == null ? 0.0 : ((Number) citationSample.get("num")).doubleValue();
            double den = ((Number) citationSample.get("den")).doubleValue();
            qa.put("citationAccuracy", den == 0 ? null : num / den);
            qa.put("citationAccuracyNumerator", num);
            qa.put("citationAccuracyDenominator", den);
        } else {
            qa.put("citationAccuracy", null);
            qa.put("citationAccuracyNumerator", null);
            qa.put("citationAccuracyDenominator", null);
        }
        qa.put("humanReviewedCases", queryRepo.countHumanReviewedCasesSince(week, kbId));
        qa.put("negativeFeedbackRate", rate(negative, feedback));
        out.put("qa", qa);
        Map<String, Object> index = new LinkedHashMap<>();
        index.put("dlqSize", outboxRepo.unresolvedDlqCount());
        index.put("pendingOutbox", outboxRepo.countPending());
        index.put("staleDocsCount", catalog.countStaleDocuments(now.minus(props.getIngest().getStaleThreshold())));
        index.put("indexSuccessRate", Double.isNaN(metrics.indexSuccessRate5m()) ? null : metrics.indexSuccessRate5m());
        index.put("partialIndexCount", ops.countOpenPartialDiffs());
        index.put("aclMismatchCount", content.countAclMismatch());
        out.put("index", index);
        return out;
    }

    public Map<String, Object> timeseries(String metric, String kbId, Integer minutes, Integer bucketSeconds) {
        String m = metric == null || metric.isBlank() ? "queries" : metric.trim();
        if (!METRICS.contains(m)) {
            throw new com.example.kb.common.KbException(com.example.kb.common.ErrorCode.VALIDATION_FAILED,
                    "metric 只能为 " + METRICS);
        }
        int mins = minutes == null ? 60 : Math.max(1, Math.min(1440, minutes));
        int bucket = bucketSeconds == null ? 60 : Math.max(10, Math.min(86400, bucketSeconds));
        Instant since = Instant.now().minus(Duration.ofMinutes(mins));
        List<Map<String, Object>> points = new ArrayList<>();
        for (Map<String, Object> row : queryRepo.timeseries(m, kbId, since, bucket)) {
            Map<String, Object> p = new LinkedHashMap<>();
            Object bucketVal = row.get("bucket");
            p.put("time", bucketVal == null ? null : String.valueOf(bucketVal));
            p.put("count", row.get("count"));
            p.put("value", row.get("value"));
            points.add(p);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("metric", m);
        out.put("kbId", kbId);
        out.put("minutes", mins);
        out.put("bucketSeconds", bucket);
        out.put("points", points);
        return out;
    }

    private static Map<String, Object> rate(long numerator, long denominator) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("numerator", numerator);
        m.put("denominator", denominator);
        m.put("value", denominator == 0 ? null : (double) numerator / denominator);
        return m;
    }
}
