import { histogramAvg, histogramQuantile, metricValue, parseAlertRules, parsePrometheusText, type AlertRule, type PromSample } from '@/utils/prometheus';
import { request } from '../client';
import type { MetricsSummary, MetricTimeseries } from '../types';
import { opsApi } from './ops';

export type MetricGroup = 'index' | 'qa';

export interface MetricDefinition {
  key: string;
  promName: string;
  label: string;
  unit: string;
  group: MetricGroup;
  kind: 'gauge' | 'counter' | 'histogram';
  /** Alert threshold in metric units (seconds for latency histograms). */
  threshold: number;
  direction: 'gt' | 'lt';
  route?: string;
  description: string;
}

/**
 * O-01 / O-02 metric definitions (spec 11.5). GAP-06: the backend has no /api/metrics/summary endpoint, so the
 * endpoint layer parses /actuator/prometheus and evaluates these thresholds client-side for display only.
 */
export const METRIC_DEFINITIONS: MetricDefinition[] = [
  { key: 'index_lag_seconds', promName: 'index_lag_seconds', label: '索引写入延迟', unit: 's', group: 'index', kind: 'gauge', threshold: 300, direction: 'gt', description: '最老 PENDING outbox 事件的积压时长（无待处理事件为 0）' },
  { key: 'failed_updates_total', promName: 'failed_updates_total', label: '失败更新总数', unit: '次', group: 'index', kind: 'counter', threshold: 10, direction: 'gt', route: '/ops/review', description: '索引写入与投递失败累计（告警口径：5 分钟增量）' },
  { key: 'dlq_size', promName: 'dlq_size', label: '死信队列长度', unit: '条', group: 'index', kind: 'gauge', threshold: 0, direction: 'gt', route: '/ops/review', description: '未解决 dead_letter 条数' },
  { key: 'stale_docs_count', promName: 'stale_docs_count', label: '陈旧文档数', unit: '篇', group: 'index', kind: 'gauge', threshold: 0, direction: 'gt', description: '超过阈值未重建索引的文档数（updated_at / sourceUpdatedAt 晚于索引完成时间）' },
  { key: 'index_success_rate', promName: 'index_success_rate', label: '索引写入成功率', unit: '', group: 'index', kind: 'gauge', threshold: 0.99, direction: 'lt', route: '/ops/review', description: '5 分钟窗口内成功写入次数 / 写入尝试次数' },
  { key: 'partial_index_count', promName: 'partial_index_count', label: '三端不一致条目', unit: '条', group: 'index', kind: 'gauge', threshold: 0, direction: 'gt', route: '/ops/review', description: '三端条目数或摘要不一致的 (document_id, revision) 数' },
  { key: 'acl_mismatch_count', promName: 'acl_mismatch_count', label: 'ACL 漂移文档数', unit: '篇', group: 'index', kind: 'gauge', threshold: 0, direction: 'gt', description: 'chunk.acl 与文档当前 ACL 摘要不一致的文档数' },
  { key: 'source_to_queue_lag_seconds', promName: 'source_to_queue_lag_seconds', label: '入队滞后', unit: 's', group: 'index', kind: 'gauge', threshold: 60, direction: 'gt', route: '/ops/review', description: '最老 PENDING outbox 事件的 created_at 距 now' },
  { key: 'queue_to_index_lag_seconds', promName: 'queue_to_index_lag_seconds', label: '入队到索引滞后', unit: 's', group: 'index', kind: 'gauge', threshold: 300, direction: 'gt', route: '/ops/review', description: '最老 PENDING 事件已等待时间' },
  { key: 'retrieval_hit_rate_at_k', promName: 'retrieval_hit_rate_at_k', label: '检索命中率@k', unit: '', group: 'qa', kind: 'gauge', threshold: 0.8, direction: 'lt', route: '/kbs', description: '5 分钟窗口内 top-k 非空查询数 / 总查询数' },
  { key: 'answer_latency_seconds', promName: 'answer_latency_seconds', label: '回答延迟 P99', unit: 's', group: 'qa', kind: 'histogram', threshold: 8, direction: 'gt', description: '问答端到端耗时（histogram 估算 P99）' },
  { key: 'citation_accuracy', promName: 'citation_accuracy', label: '引用准确率', unit: '', group: 'qa', kind: 'gauge', threshold: 0.85, direction: 'lt', route: '/kbs', description: '最近一次有效评测（有引用样本）中正确引用数 / 引用总数' },
  { key: 'negative_feedback_rate', promName: 'negative_feedback_rate', label: '负反馈率', unit: '', group: 'qa', kind: 'gauge', threshold: 0.1, direction: 'gt', route: '/ops/audit', description: '窗口内负反馈数 / 反馈总数' },
];

export const EXTRA_METRICS: MetricDefinition[] = [
  { key: 'first_token_seconds', promName: 'first_token_seconds', label: '流式首字节 P95', unit: 's', group: 'qa', kind: 'histogram', threshold: 2, direction: 'gt', description: '流式首字节耗时（histogram 估算 P95）' },
];

export interface MetricCardView {
  key: string;
  label: string;
  group: MetricGroup;
  unit: string;
  value: number | undefined;
  threshold: number;
  direction: 'gt' | 'lt';
  status: 'ok' | 'alert' | 'nodata';
  route?: string;
  description: string;
}

export interface MetricSnapshot {
  fetchedAt: string;
  cards: MetricCardView[];
  alerts: MetricCardView[];
  answerLatencyAvgSeconds?: number;
  alertRules: AlertRule[];
  rawSamples: PromSample[];
}

export function evaluateMetric(def: MetricDefinition, value: number | undefined, thresholdOverride?: number): MetricCardView {
  const threshold = thresholdOverride ?? def.threshold;
  let status: 'ok' | 'alert' | 'nodata' = 'nodata';
  if (value !== undefined && Number.isFinite(value)) {
    status = def.direction === 'gt' ? (value > threshold ? 'alert' : 'ok') : (value < threshold ? 'alert' : 'ok');
  }
  return {
    key: def.key,
    label: def.label,
    group: def.group,
    unit: def.unit,
    value,
    threshold,
    direction: def.direction,
    status,
    route: def.route,
    description: def.description,
  };
}

export function computeMetricCards(samples: PromSample[], rules: AlertRule[] = []): MetricCardView[] {
  const thresholdByMetric = new Map<string, number>();
  for (const rule of rules) {
    if (rule.metric && rule.threshold !== undefined) thresholdByMetric.set(rule.metric, rule.threshold);
  }
  const cards: MetricCardView[] = [];
  for (const def of [...METRIC_DEFINITIONS, ...EXTRA_METRICS]) {
    let value: number | undefined;
    if (def.kind === 'histogram') {
      if (def.key === 'answer_latency_seconds') value = histogramQuantile(samples, def.promName, 0.99);
      else if (def.key === 'first_token_seconds') value = histogramQuantile(samples, def.promName, 0.95);
    } else {
      value = metricValue(samples, def.promName);
    }
    cards.push(evaluateMetric(def, value, thresholdByMetric.get(def.key)));
  }
  return cards;
}

export const metricsApi = {
  /** GET /api/metrics/summary: backend-aggregated QA + index summary (citation accuracy from the latest conclusive eval run). */
  summary: (kbId?: string) => request<MetricsSummary>('/api/metrics/summary', { query: { kbId } }),
  /** GET /api/metrics/timeseries: backend historical buckets for queries/latencyMs/hitRate/feedback/negativeFeedback. */
  timeseries: (params: { metric: string; kbId?: string; minutes?: number; bucketSeconds?: number }) =>
    request<MetricTimeseries>('/api/metrics/timeseries', {
      query: {
        metric: params.metric,
        kbId: params.kbId,
        minutes: params.minutes,
        bucketSeconds: params.bucketSeconds,
      },
    }),
  /** Fetches /actuator/prometheus + /api/observability/alerts/prometheus and evaluates the metric cards. */
  async snapshot(): Promise<MetricSnapshot> {
    const [promText, rulesText] = await Promise.all([opsApi.prometheusText(), opsApi.alertRulesText()]);
    const rawSamples = parsePrometheusText(promText);
    const alertRules = parseAlertRules(rulesText);
    const cards = computeMetricCards(rawSamples, alertRules);
    return {
      fetchedAt: new Date().toISOString(),
      cards,
      alerts: cards.filter((c) => c.status === 'alert'),
      answerLatencyAvgSeconds: histogramAvg(rawSamples, 'answer_latency_seconds'),
      alertRules,
      rawSamples,
    };
  },
};
