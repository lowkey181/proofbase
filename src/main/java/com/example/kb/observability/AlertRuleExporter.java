package com.example.kb.observability;

import com.example.kb.config.KbProperties;
import org.springframework.stereotype.Component;

/** O-07 把配置的告警阈值导出为 Prometheus 告警规则（YAML）。 */
@Component
public class AlertRuleExporter {

    private final KbProperties props;

    public AlertRuleExporter(KbProperties props) {
        this.props = props;
    }

    public String prometheusRules() {
        KbProperties.Observability.Alerts a = props.getObservability().getAlerts();
        StringBuilder sb = new StringBuilder();
        sb.append("groups:\n  - name: kb-qa-system\n    rules:\n");
        rule(sb, "IndexLagHigh", "index_lag_seconds > " + fmt(a.getIndexLagSeconds()), "索引写入延迟超过阈值");
        rule(sb, "SourceToQueueLagHigh", "source_to_queue_lag_seconds > " + fmt(a.getSourceToQueueLagSeconds()), "outbox 入队滞后超过阈值");
        rule(sb, "QueueToIndexLagHigh", "queue_to_index_lag_seconds > " + fmt(a.getQueueToIndexLagSeconds()), "outbox 到索引滞后超过阈值");
        rule(sb, "FailedUpdatesHigh", "increase(failed_updates_total[5m]) > " + fmt(a.getFailedUpdates5m()), "5 分钟内索引失败更新超过阈值");
        rule(sb, "DlqNotEmpty", "dlq_size > " + fmt(a.getDlqSize()), "存在未解决死信");
        rule(sb, "StaleDocsDetected", "stale_docs_count > " + fmt(a.getStaleDocsCount()), "存在陈旧文档");
        rule(sb, "IndexSuccessRateLow", "index_success_rate < " + fmt(a.getIndexSuccessRateMin()), "索引写入成功率低于阈值");
        rule(sb, "PartialIndexDetected", "partial_index_count > " + fmt(a.getPartialIndexCount()), "存在三端不一致的索引条目");
        rule(sb, "AclMismatchDetected", "acl_mismatch_count > " + fmt(a.getAclMismatchCount()), "chunk ACL 与文档 ACL 不一致");
        rule(sb, "RetrievalHitRateLow", "retrieval_hit_rate_at_k < " + fmt(a.getRetrievalHitRateMin()), "检索命中率低于阈值");
        rule(sb, "AnswerLatencyP99High", "histogram_quantile(0.99, sum(rate(answer_latency_seconds_bucket[5m])) by (le)) > "
                + fmt(a.getAnswerLatencyP99Ms() / 1000.0), "问答 P99 延迟超过阈值");
        rule(sb, "FirstTokenP95High", "histogram_quantile(0.95, sum(rate(first_token_seconds_bucket[5m])) by (le)) > "
                + fmt(a.getFirstTokenP95Ms() / 1000.0), "流式首字节 P95 超过阈值");
        rule(sb, "CitationAccuracyLow", "citation_accuracy < " + fmt(a.getCitationAccuracyMin()), "引用准确率低于阈值");
        rule(sb, "NegativeFeedbackHigh", "negative_feedback_rate > " + fmt(a.getNegativeFeedbackRateMax()), "负反馈率超过阈值");
        return sb.toString();
    }

    private void rule(StringBuilder sb, String alert, String expr, String summary) {
        sb.append("      - alert: ").append(alert).append('\n');
        sb.append("        expr: ").append(expr).append('\n');
        sb.append("        labels:\n          severity: warning\n");
        sb.append("        annotations:\n          summary: \"").append(summary).append("\"\n");
    }

    private static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }
}
