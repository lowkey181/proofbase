/** Minimal Prometheus text exposition parser and alert-rule (YAML text) parser. */

export interface PromSample {
  name: string;
  labels: Record<string, string>;
  value: number;
}

const SAMPLE_RE = /^([a-zA-Z_:][a-zA-Z0-9_:]*)(?:\{(.*)\})?\s+(\S+)(?:\s+(\S+))?\s*$/;
const LABEL_RE = /([a-zA-Z_][a-zA-Z0-9_]*)\s*=\s*"((?:\\.|[^"\\])*)"/g;

function unescapeLabel(value: string): string {
  return value.replace(/\\n/g, '\n').replace(/\\"/g, '"').replace(/\\\\/g, '\\');
}

function parseValue(raw: string): number {
  if (raw === 'NaN') return Number.NaN;
  if (raw === '+Inf') return Number.POSITIVE_INFINITY;
  if (raw === '-Inf') return Number.NEGATIVE_INFINITY;
  return Number(raw);
}

/** Parses the text returned by /actuator/prometheus. Comment lines (# HELP / # TYPE) are skipped. */
export function parsePrometheusText(text: string): PromSample[] {
  const samples: PromSample[] = [];
  if (!text) return samples;
  for (const rawLine of text.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith('#')) continue;
    const match = SAMPLE_RE.exec(line);
    if (!match) continue;
    const name = match[1];
    const labels: Record<string, string> = {};
    if (match[2]) {
      let m: RegExpExecArray | null;
      LABEL_RE.lastIndex = 0;
      while ((m = LABEL_RE.exec(match[2])) !== null) {
        labels[m[1]] = unescapeLabel(m[2]);
      }
    }
    const value = parseValue(match[3]);
    samples.push({ name, labels, value });
  }
  return samples;
}

function labelsMatch(sampleLabels: Record<string, string>, expected?: Record<string, string>): boolean {
  if (!expected) return true;
  return Object.entries(expected).every(([k, v]) => sampleLabels[k] === v);
}

export function findSamples(samples: PromSample[], name: string, labels?: Record<string, string>): PromSample[] {
  return samples.filter((s) => s.name === name && labelsMatch(s.labels, labels));
}

export function metricValue(samples: PromSample[], name: string, labels?: Record<string, string>): number | undefined {
  const found = findSamples(samples, name, labels);
  return found.length > 0 ? found[0].value : undefined;
}

export function sumMetric(samples: PromSample[], name: string, labels?: Record<string, string>): number | undefined {
  const found = findSamples(samples, name, labels);
  if (found.length === 0) return undefined;
  return found.reduce((acc, s) => acc + (Number.isFinite(s.value) ? s.value : 0), 0);
}

/** Average of a histogram: <base>_sum / <base>_count. */
export function histogramAvg(samples: PromSample[], base: string): number | undefined {
  const sum = sumMetric(samples, `${base}_sum`);
  const count = sumMetric(samples, `${base}_count`);
  if (sum === undefined || count === undefined || count === 0) return undefined;
  return sum / count;
}

/** Quantile estimate from cumulative histogram buckets (<base>_bucket{le="..."}). */
export function histogramQuantile(samples: PromSample[], base: string, quantile: number): number | undefined {
  const buckets = samples
    .filter((s) => s.name === `${base}_bucket` && s.labels.le !== undefined)
    .map((s) => ({ le: s.labels.le === '+Inf' ? Number.POSITIVE_INFINITY : Number(s.labels.le), count: s.value }))
    .filter((b) => Number.isFinite(b.le) || b.le === Number.POSITIVE_INFINITY)
    .sort((a, b) => a.le - b.le);
  if (buckets.length === 0) return undefined;
  const total = buckets[buckets.length - 1].count;
  if (!Number.isFinite(total) || total <= 0) return undefined;
  const rank = quantile * total;
  let prevCount = 0;
  let prevLe = 0;
  for (const bucket of buckets) {
    if (bucket.count >= rank) {
      if (!Number.isFinite(bucket.le)) return prevLe;
      const span = bucket.count - prevCount;
      if (span <= 0) return bucket.le;
      const fraction = (rank - prevCount) / span;
      return prevLe + (bucket.le - prevLe) * fraction;
    }
    prevCount = bucket.count;
    prevLe = bucket.le;
  }
  return prevLe;
}

// ---------- 告警规则（由 /api/observability/alerts/prometheus 导出为 text/YAML） ----------

export interface AlertRule {
  alert: string;
  expr: string;
  metric?: string;
  operator?: 'gt' | 'lt';
  threshold?: number;
}

const ALERT_METRIC_MAP: Record<string, string> = {
  IndexLagHigh: 'index_lag_seconds',
  SourceToQueueLagHigh: 'source_to_queue_lag_seconds',
  QueueToIndexLagHigh: 'queue_to_index_lag_seconds',
  FailedUpdatesHigh: 'failed_updates_total',
  DlqNotEmpty: 'dlq_size',
  StaleDocsDetected: 'stale_docs_count',
  IndexSuccessRateLow: 'index_success_rate',
  PartialIndexDetected: 'partial_index_count',
  AclMismatchDetected: 'acl_mismatch_count',
  RetrievalHitRateLow: 'retrieval_hit_rate_at_k',
  AnswerLatencyP99High: 'answer_latency_seconds',
  FirstTokenP95High: 'first_token_seconds',
  CitationAccuracyLow: 'citation_accuracy',
  NegativeFeedbackHigh: 'negative_feedback_rate',
};

export function parseAlertRules(text: string): AlertRule[] {
  const rules: AlertRule[] = [];
  if (!text) return rules;
  let current: AlertRule | null = null;
  for (const rawLine of text.split(/\r?\n/)) {
    const line = rawLine.trim();
    const alertMatch = /^-\s*alert:\s*(\S+)/.exec(line);
    if (alertMatch) {
      if (current) rules.push(current);
      current = { alert: alertMatch[1], expr: '' };
      continue;
    }
    const exprMatch = /^expr:\s*(.+)$/.exec(line);
    if (exprMatch && current) {
      current.expr = exprMatch[1].trim();
    }
  }
  if (current) rules.push(current);
  for (const rule of rules) {
    const thresholdMatch = /(?:>|<)\s*([0-9]+(?:\.[0-9]+)?)/.exec(rule.expr);
    if (thresholdMatch) {
      rule.threshold = Number(thresholdMatch[1]);
      rule.operator = rule.expr.includes('<') && !rule.expr.includes('>') ? 'lt' : 'gt';
    }
    rule.metric = ALERT_METRIC_MAP[rule.alert] || extractMetric(rule.expr);
  }
  return rules;
}

function extractMetric(expr: string): string | undefined {
  const m = /([a-z_][a-z0-9_]+)(?:_bucket)?/.exec(expr);
  return m ? m[1] : undefined;
}
