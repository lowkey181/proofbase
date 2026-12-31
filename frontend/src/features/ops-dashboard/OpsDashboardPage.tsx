import { useEffect, useMemo, useState } from 'react';
import { Alert, App, Button, Card, Col, List, Row, Select, Space, Statistic, Tag, Typography } from 'antd';
import { Line } from '@ant-design/charts';
import { ExclamationCircleOutlined, ReloadOutlined, SyncOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { ApiError } from '@/api/client';
import { errorMessage } from '@/api/dictionaries';
import { metricsApi, type MetricCardView, type MetricSnapshot } from '@/api/endpoints/metrics';
import { opsApi } from '@/api/endpoints/ops';
import { ErrorState } from '@/components/common/ErrorState';
import { JsonBlock } from '@/components/common/JsonBlock';
import { LoadingBlock } from '@/components/common/LoadingBlock';
import { MetricGrid, formatMetricDisplay } from '@/components/common/MetricCard';
import { usePermission } from '@/hooks/usePermission';
import { PageHeader } from '@/components/common/PageHeader';
import { StatusTag } from '@/components/common/StatusTag';
import { formatDateTime, formatDuration, formatNumber, formatRate, formatSeconds } from '@/utils/format';
import { queryKeys } from '@/utils/queryKeys';

const TREND_METRICS = [
  { value: 'queries', label: '查询量（queries）' },
  { value: 'latencyMs', label: '平均回答延迟 ms（latencyMs）' },
  { value: 'hitRate', label: '检索命中率（hitRate）' },
  { value: 'feedback', label: '反馈数（feedback）' },
  { value: 'negativeFeedback', label: '负反馈数（negativeFeedback）' },
];

function displayValue(card: MetricCardView): string {
  if (card.value === undefined || Number.isNaN(card.value)) return '无数据';
  const display = formatMetricDisplay(card.value, card.unit);
  return display.suffix ? `${display.text} ${display.suffix}` : display.text;
}

function rateText(rate: { value?: number | null; numerator?: number; denominator?: number } | null | undefined): string {
  if (!rate || rate.value === null || rate.value === undefined) return '暂无';
  return `${formatRate(rate.value)}（${rate.numerator ?? 0}/${rate.denominator ?? 0}）`;
}

/** Ops dashboard (F-OPS-01..04): backend summary + real timeseries + Prometheus cards/alerts + index health. */
export default function OpsDashboardPage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { message } = App.useApp();
  const canWriteOps = usePermission('ops:write');
  const [searchParams] = useSearchParams();
  const focusKey = searchParams.get('focus');
  const [trendMetric, setTrendMetric] = useState('queries');
  const [trendMinutes, setTrendMinutes] = useState(60);
  const [bucketSeconds, setBucketSeconds] = useState(60);

  const metricsQuery = useQuery({
    queryKey: queryKeys.metrics(),
    queryFn: () => metricsApi.snapshot(),
    refetchInterval: 15_000,
  });
  const summaryQuery = useQuery({
    queryKey: queryKeys.metricsSummary(),
    queryFn: () => metricsApi.summary(),
    refetchInterval: 15_000,
  });
  const timeseriesQuery = useQuery({
    queryKey: queryKeys.metricsTimeseries(trendMetric, undefined, trendMinutes, bucketSeconds),
    queryFn: () => metricsApi.timeseries({ metric: trendMetric, minutes: trendMinutes, bucketSeconds }),
    refetchInterval: 30_000,
  });
  const indexHealthQuery = useQuery({
    queryKey: queryKeys.indexHealth(),
    queryFn: () => opsApi.indexHealth(),
    refetchInterval: 30_000,
  });

  const snapshot: MetricSnapshot | undefined = metricsQuery.data;
  const summary = summaryQuery.data;

  useEffect(() => {
    if (!focusKey || !snapshot) return;
    const el = document.getElementById(`metric-card-${focusKey}`);
    if (el) el.scrollIntoView({ behavior: 'smooth', block: 'center' });
  }, [focusKey, snapshot]);

  const reconcileMutation = useMutation({
    mutationFn: () => opsApi.startReconcile(),
    onSuccess: () => {
      void message.success('已触发对账（POST /api/reconcile），结果将在复核中心差异列表刷新');
      void queryClient.invalidateQueries({ queryKey: ['reconcile-diffs'] });
      void queryClient.invalidateQueries({ queryKey: ['index-health'] });
      void queryClient.invalidateQueries({ queryKey: ['metrics'] });
      void queryClient.invalidateQueries({ queryKey: ['metrics-summary'] });
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message),
  });

  const indexCards = useMemo(() => (snapshot?.cards ?? []).filter((c) => c.group === 'index'), [snapshot]);
  const qaCards = useMemo(() => (snapshot?.cards ?? []).filter((c) => c.group === 'qa' && c.key !== 'first_token_seconds'), [snapshot]);
  const extraCards = useMemo(() => (snapshot?.cards ?? []).filter((c) => c.key === 'first_token_seconds'), [snapshot]);

  const trendData = useMemo(() => {
    return (timeseriesQuery.data?.points ?? [])
      .filter((p) => p.time !== null)
      .map((p) => ({
        time: formatDateTime(p.time).slice(11, 19),
        fullTime: formatDateTime(p.time),
        value: Number((p.value ?? 0).toFixed(4)),
        count: p.count ?? 0,
      }));
  }, [timeseriesQuery.data]);

  const onCardClick = (card: MetricCardView) => {
    if (card.route) navigate(card.route);
  };

  if (metricsQuery.isLoading && !snapshot) return <LoadingBlock rows={8} />;

  return (
    <div>
      <PageHeader
        title="运营看板"
        description="索引链路 9 项指标 + 问答链路 4 项指标；聚合摘要与历史趋势来自 /api/metrics/summary 与 /api/metrics/timeseries，指标卡与阈值解析自 Prometheus 与告警规则。"
        breadcrumb={[{ title: '运营' }, { title: '运营看板' }]}
        extra={
          <>
            {canWriteOps ? (
              <Button icon={<SyncOutlined />} loading={reconcileMutation.isPending} onClick={() => reconcileMutation.mutate()}>
                触发对账
              </Button>
            ) : null}
            <Button
              icon={<ReloadOutlined />}
              onClick={() => {
                void metricsQuery.refetch();
                void summaryQuery.refetch();
                void timeseriesQuery.refetch();
                void indexHealthQuery.refetch();
              }}
            >
              刷新指标
            </Button>
          </>
        }
      />

      {metricsQuery.error ? <ErrorState error={metricsQuery.error} title="指标抓取失败" onRetry={() => void metricsQuery.refetch()} /> : null}

      <Card
        size="small"
        title="聚合摘要（GET /api/metrics/summary）"
        style={{ marginBottom: 12 }}
        extra={<Typography.Text type="secondary">生成时间：{formatDateTime(summary?.generatedAt)}</Typography.Text>}
      >
        {summaryQuery.isLoading ? (
          <Typography.Text>加载聚合摘要…</Typography.Text>
        ) : summaryQuery.error ? (
          <ErrorState error={summaryQuery.error} onRetry={() => void summaryQuery.refetch()} compact />
        ) : summary ? (
          <>
            <Typography.Text strong>问答链路</Typography.Text>
            <Row gutter={[12, 12]} style={{ marginTop: 6, marginBottom: 12 }}>
              <Col span={4}>
                <Statistic title="5 分钟查询量" value={summary.qa.queriesLast5m} valueStyle={{ fontSize: 18 }} />
              </Col>
              <Col span={5}>
                <Statistic title="检索命中率" value={rateText(summary.qa.retrievalHitRate)} valueStyle={{ fontSize: 15 }} />
              </Col>
              <Col span={4}>
                <Statistic
                  title="平均回答延迟"
                  value={summary.qa.avgLatencyMs === null ? '—' : formatDuration(summary.qa.avgLatencyMs)}
                  valueStyle={{ fontSize: 16 }}
                />
              </Col>
              <Col span={5}>
                <Statistic
                  title={`引用准确率（最近一次评测${summary.qa.citationAccuracyDenominator ? ` · ${summary.qa.citationAccuracyNumerator ?? 0}/${summary.qa.citationAccuracyDenominator} 条引用` : ''}）`}
                  value={summary.qa.citationAccuracy === null ? '暂无评测' : formatRate(summary.qa.citationAccuracy)}
                  valueStyle={{ fontSize: 15 }}
                />
              </Col>
              <Col span={6}>
                <Statistic title="负反馈率（1 小时）" value={rateText(summary.qa.negativeFeedbackRate)} valueStyle={{ fontSize: 15 }} />
              </Col>
            </Row>
            <Typography.Text strong>索引链路</Typography.Text>
            <Row gutter={[12, 12]} style={{ marginTop: 6 }}>
              <Col span={4}>
                <Statistic title="死信队列" value={summary.index.dlqSize} valueStyle={{ fontSize: 18, color: summary.index.dlqSize > 0 ? '#ff4d4f' : undefined }} />
              </Col>
              <Col span={4}>
                <Statistic title="待投递 outbox" value={summary.index.pendingOutbox} valueStyle={{ fontSize: 18 }} />
              </Col>
              <Col span={4}>
                <Statistic title="陈旧文档" value={summary.index.staleDocsCount} valueStyle={{ fontSize: 18 }} />
              </Col>
              <Col span={4}>
                <Statistic
                  title="索引写入成功率"
                  value={summary.index.indexSuccessRate === null ? '—' : formatRate(summary.index.indexSuccessRate)}
                  valueStyle={{ fontSize: 15 }}
                />
              </Col>
              <Col span={4}>
                <Statistic title="三端不一致" value={summary.index.partialIndexCount} valueStyle={{ fontSize: 18 }} />
              </Col>
              <Col span={4}>
                <Statistic title="ACL 漂移文档" value={summary.index.aclMismatchCount} valueStyle={{ fontSize: 18 }} />
              </Col>
            </Row>
          </>
        ) : null}
      </Card>

      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 12 }}
        message="数据来源说明"
        description="聚合摘要与趋势来自后端 /api/metrics/summary 与 /api/metrics/timeseries（基于 query_log / feedback / outbox 实时聚合，引用准确率取最近一次产生引用样本的评测运行（正确引用数 / 引用总数））；指标卡与告警阈值仍解析自 /actuator/prometheus 与 /api/observability/alerts/prometheus。"
      />

      {snapshot ? (
        <>
          <Card
            size="small"
            title="当前越限指标（F-OPS-04，实时抓取）"
            style={{ marginBottom: 12 }}
            extra={<Typography.Text type="secondary">最近抓取：{formatDateTime(snapshot.fetchedAt)} · 告警规则 {snapshot.alertRules.length} 条</Typography.Text>}
          >
            {snapshot.alerts.length === 0 ? (
              <Typography.Text type="secondary">当前没有越限指标。</Typography.Text>
            ) : (
              <List
                size="small"
                dataSource={snapshot.alerts}
                renderItem={(a) => {
                  return (
                    <List.Item
                      actions={[
                        <Button key="go" type="link" size="small" onClick={() => (a.route ? navigate(a.route) : navigate(`/ops?focus=${a.key}`))}>
                          {a.route ? '前往处理' : '查看指标卡'}
                        </Button>,
                      ]}
                    >
                      <List.Item.Meta
                        avatar={<ExclamationCircleOutlined style={{ color: '#ff4d4f', fontSize: 18 }} />}
                        title={
                          <Space wrap>
                            <Typography.Text strong>{a.label}</Typography.Text>
                            <Tag color="red">越限</Tag>
                            <Typography.Text type="secondary" className="mono">{a.key}</Typography.Text>
                          </Space>
                        }
                        description={
                          <Space wrap>
                            <span>当前值：{displayValue(a)}</span>
                            <span>阈值：{a.direction === 'gt' ? '>' : '<'} {a.threshold}{a.unit === 's' ? ' s' : a.unit ? ` ${a.unit}` : ''}</span>
                            <span>状态口径：最近一次抓取的实时越限（非历史告警记录，不展示首次越限/持续时长）</span>
                          </Space>
                        }
                      />
                    </List.Item>
                  );
                }}
              />
            )}
          </Card>

          <Card size="small" title={`索引链路指标（${indexCards.length} 项，F-OPS-01）`} style={{ marginBottom: 12 }}>
            <MetricGrid cards={indexCards} onSelect={onCardClick} columns={3} />
          </Card>

          <Card size="small" title={`问答链路指标（${qaCards.length} 项 + 首字节，F-OPS-02）`} style={{ marginBottom: 12 }}>
            <MetricGrid cards={[...qaCards, ...extraCards]} onSelect={onCardClick} columns={3} />
          </Card>

          <Card
            size="small"
            title="历史趋势（GET /api/metrics/timeseries）"
            style={{ marginBottom: 12 }}
            extra={
              <Space wrap>
                <Select style={{ width: 220 }} value={trendMetric} options={TREND_METRICS} onChange={setTrendMetric} aria-label="趋势指标" />
                <Select
                  style={{ width: 130 }}
                  value={trendMinutes}
                  options={[
                    { value: 60, label: '最近 1 小时' },
                    { value: 360, label: '最近 6 小时' },
                    { value: 1440, label: '最近 24 小时' },
                  ]}
                  onChange={setTrendMinutes}
                  aria-label="时间范围"
                />
                <Select
                  style={{ width: 120 }}
                  value={bucketSeconds}
                  options={[
                    { value: 60, label: '60 秒桶' },
                    { value: 300, label: '5 分钟桶' },
                    { value: 900, label: '15 分钟桶' },
                  ]}
                  onChange={setBucketSeconds}
                  aria-label="时间粒度"
                />
              </Space>
            }
          >
            {timeseriesQuery.isLoading ? (
              <Typography.Text>加载趋势数据…</Typography.Text>
            ) : timeseriesQuery.error ? (
              <ErrorState error={timeseriesQuery.error} onRetry={() => void timeseriesQuery.refetch()} compact />
            ) : trendData.length > 0 ? (
              <>
                <Line
                  data={trendData}
                  xField="time"
                  yField="value"
                  height={260}
                  axis={{ x: { title: false }, y: { title: false } }}
                  point={{ size: 3 }}
                  tooltip={{ items: [{ channel: 'y', name: TREND_METRICS.find((m) => m.value === trendMetric)?.label || trendMetric }] }}
                />
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  统计窗口：最近 {timeseriesQuery.data?.minutes} 分钟，桶大小 {timeseriesQuery.data?.bucketSeconds} 秒，共 {trendData.length} 个桶。
                </Typography.Text>
              </>
            ) : (
              <Alert
                type="info"
                showIcon
                message="所选时间窗口内暂无趋势数据"
                description="查询日志、反馈或评测运行产生数据后，后端按桶聚合的曲线会显示在这里；可调整时间范围或桶大小后重试。"
              />
            )}
          </Card>

          <Card
            size="small"
            title="索引健康（GET /api/index/health）"
            extra={<Typography.Text type="secondary">生成时间：{formatDateTime(indexHealthQuery.data?.generatedAt)}</Typography.Text>}
          >
            {indexHealthQuery.isLoading ? (
              <Typography.Text>加载中…</Typography.Text>
            ) : indexHealthQuery.error ? (
              <ErrorState error={indexHealthQuery.error} onRetry={() => void indexHealthQuery.refetch()} compact />
            ) : indexHealthQuery.data ? (
              <>
                <Space size={24} style={{ marginBottom: 8 }} wrap>
                  <Statistic title="健康状态" value={indexHealthQuery.data.healthy ? '健康' : '存在差异'} valueStyle={{ color: indexHealthQuery.data.healthy ? '#16a34a' : '#ff4d4f', fontSize: 18 }} />
                  <Statistic title="缺失（MISSING）" value={indexHealthQuery.data.counts.missing} valueStyle={{ fontSize: 18 }} />
                  <Statistic title="陈旧（STALE）" value={indexHealthQuery.data.counts.stale} valueStyle={{ fontSize: 18 }} />
                  <Statistic title="版本不一致" value={indexHealthQuery.data.counts.versionMismatch} valueStyle={{ fontSize: 18 }} />
                </Space>
                <Row gutter={12}>
                  <Col span={8}>
                    <Typography.Text strong>缺失条目（VECTOR / LEXICAL / GRAPH）</Typography.Text>
                    {indexHealthQuery.data.missing.length === 0 ? <div className="muted">无</div> : <JsonBlock value={indexHealthQuery.data.missing.slice(0, 5)} maxHeight={160} />}
                  </Col>
                  <Col span={8}>
                    <Typography.Text strong>陈旧文档</Typography.Text>
                    {indexHealthQuery.data.stale.length === 0 ? <div className="muted">无</div> : <JsonBlock value={indexHealthQuery.data.stale.slice(0, 5)} maxHeight={160} />}
                  </Col>
                  <Col span={8}>
                    <Typography.Text strong>版本不一致</Typography.Text>
                    {indexHealthQuery.data.versionMismatch.length === 0 ? <div className="muted">无</div> : <JsonBlock value={indexHealthQuery.data.versionMismatch.slice(0, 5)} maxHeight={160} />}
                  </Col>
                </Row>
                {indexHealthQuery.data.graph && indexHealthQuery.data.graph.length > 0 ? (
                  <div style={{ marginTop: 8 }}>
                    <Typography.Text strong>图谱健康</Typography.Text>
                    <Row gutter={12} style={{ marginTop: 4 }}>
                      {indexHealthQuery.data.graph.map((g) => (
                        <Col key={g.kbId} span={8}>
                          <Space size={8} wrap>
                            <span className="mono" style={{ fontSize: 11 }}>{g.kbId}</span>
                            <Tag>实体 {g.entities}</Tag>
                            <Tag>关系 {g.relations}</Tag>
                            <Tag color={g.neo4jAvailable ? 'green' : 'orange'}>Neo4j {g.neo4jAvailable ? '可用' : '不可用'}</Tag>
                          </Space>
                        </Col>
                      ))}
                    </Row>
                  </div>
                ) : null}
                <Space style={{ marginTop: 8 }} wrap>
                  <StatusTag status={indexHealthQuery.data.healthy ? 'OK' : 'OPEN'} labels={{ OK: '三端一致', OPEN: '需对账修复' }} />
                  <Button size="small" type="link" onClick={() => navigate('/ops/review')}>
                    前往复核中心查看对账差异
                  </Button>
                  <Typography.Text type="secondary">
                    指标补充：索引写入成功率 {snapshot.cards.find((c) => c.key === 'index_success_rate')?.value?.toFixed(4) ?? '—'}，平均回答延迟{' '}
                    {snapshot.answerLatencyAvgSeconds !== undefined ? formatSeconds(snapshot.answerLatencyAvgSeconds) : '—'}，死信 {formatNumber(summary?.index.dlqSize)}。
                  </Typography.Text>
                </Space>
              </>
            ) : null}
          </Card>
        </>
      ) : null}
    </div>
  );
}
