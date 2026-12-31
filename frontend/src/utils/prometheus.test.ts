import { describe, expect, it } from 'vitest';
import { histogramAvg, histogramQuantile, metricValue, parseAlertRules, parsePrometheusText } from './prometheus';
import { computeMetricCards, METRIC_DEFINITIONS } from '@/api/endpoints/metrics';

const SAMPLE = `# HELP index_lag_seconds lag
# TYPE index_lag_seconds gauge
index_lag_seconds 420
dlq_size 2
index_success_rate 0.995
retrieval_hit_rate_at_k{k="10"} 0.75
failed_updates_total 3
answer_latency_seconds_bucket{le="0.1"} 2
answer_latency_seconds_bucket{le="0.5"} 4
answer_latency_seconds_bucket{le="1.0"} 5
answer_latency_seconds_bucket{le="+Inf"} 5
answer_latency_seconds_sum 1.8
answer_latency_seconds_count 5
`;

describe('parsePrometheusText', () => {
  it('parses gauges, counters and labelled samples', () => {
    const samples = parsePrometheusText(SAMPLE);
    expect(metricValue(samples, 'index_lag_seconds')).toBe(420);
    expect(metricValue(samples, 'retrieval_hit_rate_at_k', { k: '10' })).toBe(0.75);
    expect(metricValue(samples, 'retrieval_hit_rate_at_k', { k: '5' })).toBeUndefined();
  });

  it('computes histogram average and quantiles', () => {
    const samples = parsePrometheusText(SAMPLE);
    expect(histogramAvg(samples, 'answer_latency_seconds')).toBeCloseTo(1.8 / 5, 6);
    // rank = 0.99 * 5 = 4.95，落在 (0.5, 1.0] 桶：0.5 + (4.95-4)/(5-4) * 0.5 = 0.975
    expect(histogramQuantile(samples, 'answer_latency_seconds', 0.99)).toBeCloseTo(0.975, 3);
    expect(histogramQuantile(samples, 'answer_latency_seconds', 0.5)).toBeCloseTo(0.2, 3);
  });
});

describe('parseAlertRules', () => {
  it('extracts alert name, metric, operator and threshold from the exported YAML text', () => {
    const rules = parseAlertRules(`groups:
  - name: kb-qa-system
    rules:
      - alert: IndexLagHigh
        expr: index_lag_seconds > 300
      - alert: IndexSuccessRateLow
        expr: index_success_rate < 0.99
      - alert: AnswerLatencyP99High
        expr: histogram_quantile(0.99, sum(rate(answer_latency_seconds_bucket[5m])) by (le)) > 8
`);
    expect(rules).toHaveLength(3);
    expect(rules[0]).toMatchObject({ alert: 'IndexLagHigh', metric: 'index_lag_seconds', operator: 'gt', threshold: 300 });
    expect(rules[1]).toMatchObject({ alert: 'IndexSuccessRateLow', metric: 'index_success_rate', operator: 'lt', threshold: 0.99 });
    expect(rules[2]).toMatchObject({ alert: 'AnswerLatencyP99High', metric: 'answer_latency_seconds', operator: 'gt', threshold: 8 });
  });
});

describe('computeMetricCards', () => {
  it('exposes 9 index metrics and 4 QA metrics plus first token, and flags breached thresholds', () => {
    const samples = parsePrometheusText(SAMPLE);
    const cards = computeMetricCards(samples);
    expect(METRIC_DEFINITIONS.filter((d) => d.group === 'index')).toHaveLength(9);
    expect(METRIC_DEFINITIONS.filter((d) => d.group === 'qa')).toHaveLength(4);
    expect(cards.find((c) => c.key === 'index_lag_seconds')).toMatchObject({ status: 'alert', value: 420 });
    expect(cards.find((c) => c.key === 'dlq_size')).toMatchObject({ status: 'alert', value: 2 });
    expect(cards.find((c) => c.key === 'retrieval_hit_rate_at_k')).toMatchObject({ status: 'alert', value: 0.75 });
    expect(cards.find((c) => c.key === 'index_success_rate')).toMatchObject({ status: 'ok', value: 0.995 });
    expect(cards.find((c) => c.key === 'stale_docs_count')).toMatchObject({ status: 'nodata' });
  });

  it('honours threshold overrides parsed from alert rules', () => {
    const samples = parsePrometheusText(SAMPLE);
    const cards = computeMetricCards(samples, [{ alert: 'IndexLagHigh', expr: 'index_lag_seconds > 600', metric: 'index_lag_seconds', operator: 'gt', threshold: 600 }]);
    expect(cards.find((c) => c.key === 'index_lag_seconds')).toMatchObject({ status: 'ok', threshold: 600 });
  });
});
