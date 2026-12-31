import { useEffect, useMemo, useState } from 'react';
import {
  Alert,
  App,
  Button,
  Card,
  Col,
  Descriptions,
  Form,
  Input,
  Modal,
  Row,
  Select,
  Space,
  Statistic,
  Table,
  Tag,
  Tooltip,
  Typography,
} from 'antd';
import {
  CloudUploadOutlined,
  DeleteOutlined,
  DownloadOutlined,
  EditOutlined,
  PlayCircleOutlined,
  PlusOutlined,
  RobotOutlined,
  ReloadOutlined,
} from '@ant-design/icons';
import { Column } from '@ant-design/charts';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useParams, useSearchParams } from 'react-router-dom';
import { ApiError } from '@/api/client';
import { CATEGORY_LABELS, errorMessage } from '@/api/dictionaries';
import { evalApi } from '@/api/endpoints/eval';
import { kbApi } from '@/api/endpoints/kb';
import { snapshotsApi } from '@/api/endpoints/snapshots';
import { CopyableText } from '@/components/common/CopyableText';
import { DataTable } from '@/components/common/DataTable';
import { EmptyState } from '@/components/common/EmptyState';
import { ErrorState } from '@/components/common/ErrorState';
import { PageHeader } from '@/components/common/PageHeader';
import { StatusTag } from '@/components/common/StatusTag';
import { pollInterval, usePermission } from '@/hooks/usePermission';
import { useAppStore } from '@/stores/app';
import { downloadText, toCsv } from '@/utils/download';
import { formatCost, formatDateTime, formatDuration, formatNumber, truncateText } from '@/utils/format';
import { BulkGenerateModal, ImportQuestionsModal, QuestionEditorModal } from './QuestionAuthoring';
import { queryKeys } from '@/utils/queryKeys';
import type { EvalMetrics, EvalQuestion, EvalRate, EvalReport, EvalRun } from '@/api/types';

function hasRate(rate: EvalRate | null | undefined): rate is EvalRate {
  if (!rate) return false;
  return typeof rate.numerator === 'number' && Number.isFinite(rate.numerator) && typeof rate.denominator === 'number' && Number.isFinite(rate.denominator);
}

/** EvalRate.value may be null when the denominator is 0 (e.g. 0/0); never call toFixed on it unguarded. */
function finiteRateValue(rate: EvalRate | null | undefined): number | null {
  if (!rate) return null;
  return typeof rate.value === 'number' && Number.isFinite(rate.value) ? rate.value : null;
}

function formatRateNumber(rate: EvalRate | null | undefined): string {
  const value = finiteRateValue(rate);
  return value === null ? '—' : value.toFixed(4);
}

/** F-EVAL-04: rates without numerator/denominator are flagged red instead of being silently hidden. */
function RateCell({ rate, label }: { rate?: EvalRate | null; label?: string }) {
  if (!rate) {
    return <Tag color="red">{label ? `${label}缺少数据` : '缺少指标'}</Tag>;
  }
  if (!hasRate(rate)) {
    return (
      <Tag color="red" data-testid="rate-missing">
        缺少分子或分母
      </Tag>
    );
  }
  return (
    <span>
      {formatNumber(rate.numerator, 2)} / {formatNumber(rate.denominator, 2)} = <b>{formatRateNumber(rate)}</b>
    </span>
  );
}

function getRate(metrics: EvalMetrics | null | undefined, path: string): EvalRate | undefined {
  let cur: unknown = metrics;
  for (const part of path.split('.')) {
    if (cur && typeof cur === 'object') cur = (cur as Record<string, unknown>)[part];
    else return undefined;
  }
  return cur && typeof cur === 'object' ? (cur as EvalRate) : undefined;
}

// ---------- 报告视图（F-EVAL-04 / 05 / 07） ----------

function ReportView({ report, runId }: { report: EvalReport; runId: string }) {
  const { message } = App.useApp();
  const [reviewQuestion, setReviewQuestion] = useState<string | undefined>();
  const [reviewAnswer, setReviewAnswer] = useState<'CORRECT' | 'WRONG' | undefined>();
  const [reviewCitation, setReviewCitation] = useState<'CORRECT' | 'WRONG' | undefined>();
  const [reviewComment, setReviewComment] = useState('');
  const queryClient = useQueryClient();
  const { data: failedSamples } = useQuery({
    queryKey: queryKeys.failedSamples({ page: 0, size: 100, kbId: report.kbId }),
    queryFn: () => evalApi.listFailedSamples({ page: 0, size: 100, kbId: report.kbId }),
  });
  const reviewMutation = useMutation({
    mutationFn: () => {
      if (!reviewQuestion) throw new Error('请选择需要复核的题目');
      return evalApi.review(runId, reviewQuestion, {
        verdict: reviewAnswer,
        answerCorrect: reviewAnswer === undefined ? undefined : reviewAnswer === 'CORRECT',
        citationCorrect: reviewCitation === undefined ? undefined : reviewCitation === 'CORRECT',
        comment: reviewComment.trim() || undefined,
      });
    },
    onSuccess: () => {
      void message.success('复核结论已回写');
      setReviewComment('');
      void queryClient.invalidateQueries({ queryKey: ['eval-report', runId] });
      void queryClient.invalidateQueries({ queryKey: ['eval-run', runId] });
    },
    onError: (err: Error) => void message.error(err.message || '复核回写失败'),
  });

  const current = report.current;
  const baseline = report.baseline;
  const comp = report.comparison;
  const validation = report.validation;

  const metricRows = [
    { key: 'Recall@K', path: 'retrieval.recallAtK', target: current.gate?.thresholds.minRecallAtK },
    { key: 'HitRate@K', path: 'retrieval.hitRateAtK' },
    { key: 'MRR', path: 'retrieval.mrr' },
    { key: 'NDCG@K', path: 'retrieval.ndcgAtK' },
    { key: 'Faithfulness', path: 'generation.faithfulness', target: current.gate?.thresholds.minFaithfulness },
    { key: '答案正确率', path: 'generation.answerAccuracy' },
    { key: '引用准确率', path: 'generation.citationAccuracy', target: current.gate?.thresholds.minCitationAccuracy },
    { key: 'ANN 近邻召回率', path: 'index.annRecall' },
  ];

  const chartData = ['Recall@K', 'HitRate@K', 'MRR', 'NDCG@K'].flatMap((name) => {
    const row = metricRows.find((m) => m.key === name)!;
    const cur = getRate(current, row.path);
    const base = getRate(baseline, row.path);
    const data: Array<{ metric: string; run: string; value: number }> = [];
    const curValue = finiteRateValue(cur);
    const baseValue = finiteRateValue(base);
    if (curValue !== null) data.push({ metric: name, run: '当前运行', value: Number(curValue.toFixed(4)) });
    if (baseValue !== null) data.push({ metric: name, run: '基线运行', value: Number(baseValue.toFixed(4)) });
    return data;
  });

  const exportCsv = () => {
    const rows: Array<Array<string | number | null | undefined>> = [['指标', '分子', '分母', '数值', '基线数值']];
    for (const row of metricRows) {
      const cur = getRate(current, row.path);
      const base = getRate(baseline, row.path);
      rows.push([row.key, hasRate(cur) ? cur.numerator : '', hasRate(cur) ? cur.denominator : '', hasRate(cur) ? cur.value : '', hasRate(base) ? base.value : '']);
    }
    if (comp) {
      rows.push(['改前对/改后对', comp.matrix.beforeRightAfterRight, comp.comparableQuestions, '', '']);
      rows.push(['改前对/改后错（回归）', comp.matrix.beforeRightAfterWrong, comp.comparableQuestions, '', '']);
      rows.push(['改前错/改后对（修复）', comp.matrix.beforeWrongAfterRight, comp.comparableQuestions, '', '']);
      rows.push(['改前错/改后错', comp.matrix.beforeWrongAfterWrong, comp.comparableQuestions, '', '']);
      rows.push(['误报条数', comp.falsePositive?.numerator, comp.falsePositive?.denominator, comp.falsePositive?.value, '']);
    }
    rows.push([]);
    rows.push(['失败样本ID', '问题', '原因', '是否已转评测题']);
    for (const s of failedSamples?.items ?? []) {
      rows.push([s.id, s.query, s.reason || '', s.promoted_question_id ? `是（${s.promoted_question_id}）` : '否']);
    }
    downloadText(`eval-report-${runId}.csv`, `\uFEFF${toCsv(rows)}`, 'text/csv;charset=utf-8');
    void message.success('CSV 已导出（含指标分子分母与失败明细）');
  };

  const exportMarkdown = () => {
    downloadText(`eval-report-${runId}.md`, report.markdown || JSON.stringify(report, null, 2), 'text/markdown;charset=utf-8');
    void message.success('Markdown 已导出');
  };

  return (
    <Space direction="vertical" size={12} style={{ width: '100%' }}>
      <Alert
        type={validation?.valid ? 'success' : 'error'}
        showIcon
        message={validation?.valid ? '报告模板校验通过（全部百分比均带分子与分母）' : `报告模板校验失败：${(validation?.errors || []).join('; ')}`}
        description={
          <Space wrap>
            <span>runId：<CopyableText text={report.runId} label=" runId" /></span>
            <span>代码版本：{report.gitCommit || 'unknown'}</span>
            <span>评测集版本：{report.evalSetVersion}</span>
            <span>完成时间：{formatDateTime(report.finishedAt)}</span>
          </Space>
        }
      />

      {report.hasBaseline && report.regressionGate ? (
        <Alert
          type={report.regressionGate.passed ? 'success' : 'error'}
          showIcon
          message={
            report.regressionGate.passed
              ? `回归闸门通过（回归率阈值 ≤ ${report.regressionGate.threshold}）`
              : `回归闸门未通过：${(report.regressionGate.reasons || []).join('；') || `回归率超过阈值 ${report.regressionGate.threshold}`}`
          }
          description={
            <Space wrap>
              <span>基线 run：{report.regressionGate.baselineRunId}</span>
              <span>可比题数：{report.regressionGate.comparableQuestions}</span>
              <span>
                回归率：
                {report.regressionGate.regressionRate
                  ? `${report.regressionGate.regressionRate.numerator} / ${report.regressionGate.regressionRate.denominator} = ${formatRateNumber(report.regressionGate.regressionRate)}`
                  : '—'}
              </span>
              <span>阈值：≤ {report.regressionGate.threshold}</span>
              <span>回归题：{(report.regressionGate.regressions || []).length} 条</span>
            </Space>
          }
        />
      ) : null}

      {current.gate ? (
        <Alert
          type={current.gate.skipped ? 'warning' : current.gate.passed ? 'success' : 'error'}
          showIcon
          message={
            current.gate.skipped
              ? current.gate.skipReason === 'insufficient_applicable_questions'
                ? '评测闸门已跳过（适用题不足，未评测）'
                : '评测闸门已跳过（无适用评测题，未评测）'
              : current.gate.passed
                ? '评测闸门通过'
                : '评测闸门未通过'
          }
          description={
            <Space direction="vertical" size={2}>
              {current.gate.skipped ? (
                <span>
                  {current.gate.skipReason === 'insufficient_applicable_questions'
                    ? `当前快照仅有 ${current.gate.applicableQuestions ?? 0} 道适用评测题（至少需要 ${current.gate.minApplicableQuestions ?? 3} 道），因此未计分、未拦截发布，但本次结果标记为“未评测”。`
                    : `当前快照中没有与评测集（共 ${current.gate.questionSetSize ?? '—'} 题）匹配的期望文档，因此未计分、未拦截发布；为本知识空间新增评测题后会自动纳入闸门。`}
                </span>
              ) : (
                <span>
                  阈值：Recall@K ≥ {current.gate.thresholds.minRecallAtK}，Faithfulness ≥ {current.gate.thresholds.minFaithfulness}，引用准确率 ≥{' '}
                  {current.gate.thresholds.minCitationAccuracy}
                </span>
              )}
              {current.gate.reasons.length > 0 ? <span>未达标原因：{current.gate.reasons.join('；')}</span> : null}
            </Space>
          }
        />
      ) : null}

      <Row gutter={12}>
        <Col span={6}>
          <Card size="small">
            <Statistic title="评测题数" value={current.retrieval?.totalQuestions ?? current.questionCount ?? '—'} />
          </Card>
        </Col>
        <Col span={6}>
          <Card size="small">
            <Statistic title="召回不足题数" value={current.retrieval?.recallDeficientCases ?? '—'} />
          </Card>
        </Col>
        <Col span={6}>
          <Card size="small">
            <Statistic title="排序不佳题数" value={current.retrieval?.rankingPoorCases ?? '—'} />
          </Card>
        </Col>
        <Col span={6}>
          <Card size="small">
            <Statistic
              title="端到端 P99 / 成本"
              value={current.endToEnd ? `${formatDuration(current.endToEnd.latencyMs.p99)} / ${formatCost(current.endToEnd.cost.total)}` : '—'}
              valueStyle={{ fontSize: 16 }}
            />
          </Card>
        </Col>
      </Row>

      <Card size="small" title="当前指标（分子 / 分母 / 数值）">
        <Table
          size="small"
          rowKey="key"
          pagination={false}
          dataSource={metricRows}
          columns={[
            { title: '指标', dataIndex: 'key', width: 150 },
            {
              title: '当前运行（分子 / 分母 = 数值）',
              key: 'current',
              render: (_, row) => {
                const rate = getRate(current, row.path);
                return (
                  <span style={!hasRate(rate) ? { color: '#ff4d4f' } : undefined}>
                    <RateCell rate={rate} />
                  </span>
                );
              },
            },
            {
              title: '基线运行（分子 / 分母 = 数值）',
              key: 'baseline',
              render: (_, row) => {
                if (!report.hasBaseline) return <Typography.Text type="secondary">无基线</Typography.Text>;
                const rate = getRate(baseline, row.path);
                return <RateCell rate={rate} label="基线" />;
              },
            },
            {
              title: '变化',
              key: 'delta',
              render: (_, row) => {
                const cur = getRate(current, row.path);
                const base = getRate(baseline, row.path);
                if (!hasRate(cur) || !hasRate(base)) return '—';
                const curValue = finiteRateValue(cur);
                const baseValue = finiteRateValue(base);
                if (curValue === null || baseValue === null) return '—';
                const delta = curValue - baseValue;
                return delta === 0 ? <Tag>持平</Tag> : delta > 0 ? <Tag color="green">+{delta.toFixed(4)}</Tag> : <Tag color="red">{delta.toFixed(4)}</Tag>;
              },
            },
          ]}
        />
      </Card>

      <Card size="small" title="回归对比矩阵（改前 / 改后）与误报口径">
        {report.hasBaseline && comp ? (
          <>
            <Row gutter={12}>
              <Col span={14}>
                <Table
                  size="small"
                  rowKey="k"
                  pagination={false}
                  dataSource={[
                    { k: '改前对', afterRight: comp.matrix.beforeRightAfterRight, afterWrong: comp.matrix.beforeRightAfterWrong },
                    { k: '改前错', afterRight: comp.matrix.beforeWrongAfterRight, afterWrong: comp.matrix.beforeWrongAfterWrong },
                  ]}
                  columns={[
                    { title: '改前 \\ 改后', dataIndex: 'k', width: 120 },
                    { title: '改后对', dataIndex: 'afterRight', render: (v: number) => <b>{v}</b> },
                    { title: '改后错（回归）', dataIndex: 'afterWrong', render: (v: number) => <span style={{ color: v > 0 ? '#ff4d4f' : undefined }}>{v}</span> },
                  ]}
                />
              </Col>
              <Col span={10}>
                <Descriptions size="small" column={1} bordered>
                  <Descriptions.Item label="可比题数">{comp.comparableQuestions} / {comp.totalQuestions}</Descriptions.Item>
                  {Object.entries(comp.percentages || {}).map(([name, rate]) => (
                    <Descriptions.Item key={name} label={name}>
                      <RateCell rate={rate} label={name} />
                    </Descriptions.Item>
                  ))}
                  <Descriptions.Item label="误报条数">
                    {hasRate(comp.falsePositive) ? (
                      <span>
                        {comp.falsePositive.numerator} / {comp.falsePositive.denominator} = {formatRateNumber(comp.falsePositive)}
                        <Typography.Text type="secondary" style={{ marginLeft: 6, fontSize: 12 }}>
                          （自动判定正确但人工复核错误 / 自动判定正确）
                        </Typography.Text>
                      </span>
                    ) : (
                      <Tag color="red">缺少分母</Tag>
                    )}
                  </Descriptions.Item>
                </Descriptions>
              </Col>
            </Row>
            {comp.regressions && comp.regressions.length > 0 ? (
              <Alert type="warning" showIcon style={{ marginTop: 8 }} message={`回归题（${comp.regressions.length}）：${comp.regressions.join(', ')}`} />
            ) : (
              <Typography.Text type="secondary" style={{ display: 'block', marginTop: 8 }}>
                无回归题；修复题：{comp.fixes?.length ?? 0} 条
              </Typography.Text>
            )}
          </>
        ) : (
          <Alert type="info" showIcon message="无基线：仅输出当前指标" description="发起运行时指定 baselineRunId（或选择同一知识空间的历史运行作为基线）即可生成对比矩阵与误报条数。" />
        )}
      </Card>

      <Card size="small" title="检索指标对比（当前运行 vs 基线运行）">
        {chartData.length > 0 ? (
          <Column
            data={chartData}
            xField="metric"
            yField="value"
            colorField="run"
            group
            height={280}
            axis={{ x: { title: false }, y: { title: false } }}
            legend={{ color: { position: 'top' } }}
          />
        ) : (
          <EmptyState title="暂无可绘制的指标" description="当前运行或基线缺少检索指标。" />
        )}
      </Card>

      <Card size="small" title="端到端与成本">
        <Descriptions size="small" column={3} bordered>
          <Descriptions.Item label="延迟 P50">{formatDuration(current.endToEnd?.latencyMs.p50)}</Descriptions.Item>
          <Descriptions.Item label="延迟 P95">{formatDuration(current.endToEnd?.latencyMs.p95)}</Descriptions.Item>
          <Descriptions.Item label="延迟 P99">{formatDuration(current.endToEnd?.latencyMs.p99)}</Descriptions.Item>
          <Descriptions.Item label="Prompt Tokens">{formatNumber(current.endToEnd?.tokens.promptTokens)}</Descriptions.Item>
          <Descriptions.Item label="Completion Tokens">{formatNumber(current.endToEnd?.tokens.completionTokens)}</Descriptions.Item>
          <Descriptions.Item label="总成本">{formatCost(current.endToEnd?.cost.total)}</Descriptions.Item>
          {current.performance ? (
            <>
              <Descriptions.Item label="检索 P99">
                {current.performance.searchLatencyMs ? `${formatDuration(current.performance.searchLatencyMs.p99)}（目标 ≤ ${current.performance.searchLatencyMs.targetP99Ms} ms）` : '—'}
              </Descriptions.Item>
              <Descriptions.Item label="流式首字节 P95">
                {current.performance.streamFirstTokenMs ? `${formatDuration(current.performance.streamFirstTokenMs.p95)}（目标 ≤ ${current.performance.streamFirstTokenMs.targetP95Ms} ms）` : '—'}
              </Descriptions.Item>
              <Descriptions.Item label="导入吞吐">
                {current.performance.importThroughput ? `${formatNumber(current.performance.importThroughput.pagesPerHour, 0)} 页/小时` : '—'}
              </Descriptions.Item>
            </>
          ) : null}
        </Descriptions>
      </Card>

      <Card size="small" title="人工复核（生成指标抽样）">
        <Space direction="vertical" size={8} style={{ width: '100%' }}>
          <Space wrap>
            <Typography.Text type="secondary">
              抽样名单（{current.generation?.humanReviewSampleSize ?? 0} 条）：
            </Typography.Text>
            <Select
              style={{ width: 220 }}
              allowClear
              placeholder="选择题目"
              value={reviewQuestion}
              options={(current.generation?.humanReviewSample || []).map((id) => ({ value: id, label: id }))}
              onChange={setReviewQuestion}
            />
            <Select
              style={{ width: 180 }}
              allowClear
              placeholder="答案是否正确"
              value={reviewAnswer}
              options={[
                { value: 'CORRECT', label: '答案正确' },
                { value: 'WRONG', label: '答案错误（计入误报）' },
              ]}
              onChange={setReviewAnswer}
            />
            <Select
              style={{ width: 180 }}
              allowClear
              placeholder="引用是否正确"
              value={reviewCitation}
              options={[
                { value: 'CORRECT', label: '引用正确' },
                { value: 'WRONG', label: '引用错误' },
              ]}
              onChange={setReviewCitation}
            />
          </Space>
          <Space.Compact style={{ width: '100%' }}>
            <Input
              placeholder="复核备注（可选，最多 1000 字）"
              maxLength={1000}
              value={reviewComment}
              onChange={(e) => setReviewComment(e.target.value)}
            />
            <Button
              type="primary"
              disabled={!reviewQuestion || (reviewAnswer === undefined && reviewCitation === undefined)}
              loading={reviewMutation.isPending}
              onClick={() => reviewMutation.mutate()}
            >
              提交复核
            </Button>
          </Space.Compact>
          <Typography.Text type="secondary">
            人工答案/引用正确性与备注会持久化到 eval_case_result；对比矩阵与误报口径优先采用人工结论。POST /api/eval/runs/&#123;id&#125;/review
          </Typography.Text>
          {comp?.humanReview ? (
            <Descriptions size="small" column={3} bordered>
              <Descriptions.Item label="已复核题数">{comp.humanReview.reviewedCases}</Descriptions.Item>
              <Descriptions.Item label="人工答案正确率">
                <RateCell rate={comp.humanReview.answerAccuracy} label="答案" />
              </Descriptions.Item>
              <Descriptions.Item label="人工引用正确率">
                <RateCell rate={comp.humanReview.citationAccuracy} label="引用" />
              </Descriptions.Item>
            </Descriptions>
          ) : null}
        </Space>
      </Card>

      <Space>
        <Button icon={<DownloadOutlined />} onClick={exportMarkdown} data-testid="export-markdown">
          导出 Markdown
        </Button>
        <Button icon={<DownloadOutlined />} onClick={exportCsv} data-testid="export-csv">
          导出 CSV
        </Button>
      </Space>
    </Space>
  );
}

// ---------- 页面 ----------

/** Evaluation center (F-EVAL-01..07). */
export default function EvaluationPage() {
  const { kbId = '' } = useParams();
  const [searchParams] = useSearchParams();
  const queryClient = useQueryClient();
  const { message, modal } = App.useApp();
  const canWrite = usePermission('eval:write');
  const recentBuilds = useAppStore((s) => s.recentBuilds);
  const recentEvals = useAppStore((s) => s.recentEvals);
  const addRecentEval = useAppStore((s) => s.addRecentEval);

  const [version, setVersion] = useState('v1');
  const [qPage, setQPage] = useState(0);
  const [qSize, setQSize] = useState(10);
  const [editorOpen, setEditorOpen] = useState(false);
  const [editingQuestion, setEditingQuestion] = useState<EvalQuestion | null>(null);
  const [importOpen, setImportOpen] = useState(false);
  const [bulkOpen, setBulkOpen] = useState(false);
  const [runModalOpen, setRunModalOpen] = useState(false);
  const [runId, setRunId] = useState<string | null>(searchParams.get('run'));
  const [runPage, setRunPage] = useState(0);
  const [runSize, setRunSize] = useState(10);
  const [samplesPage, setSamplesPage] = useState(0);
  const [selectedSampleIds, setSelectedSampleIds] = useState<React.Key[]>([]);
  const [runForm] = Form.useForm<{ snapshotId?: string; evalSetVersion: string; baselineRunId?: string }>();

  const kbEvals = useMemo(() => recentEvals.filter((e) => e.kbId === kbId), [recentEvals, kbId]);

  const { data: kb } = useQuery({ queryKey: queryKeys.kb(kbId), queryFn: () => kbApi.get(kbId), enabled: Boolean(kbId) });
  const { data: questionPage, isLoading: qLoading, error: qError, refetch: refetchQuestions } = useQuery({
    queryKey: queryKeys.evalQuestions(kbId, version, { page: qPage, size: qSize }),
    queryFn: () => evalApi.listQuestions({ kbId, version, page: qPage, size: qSize }),
    enabled: Boolean(kbId),
  });
  const { data: deploymentPage } = useQuery({
    queryKey: queryKeys.deployments(kbId, { page: 0, size: 100 }),
    queryFn: () => kbApi.deployments(kbId, { page: 0, size: 100 }),
    enabled: Boolean(kbId),
  });
  const { data: snapshotsPage } = useQuery({
    queryKey: queryKeys.snapshots(kbId, { page: 0, size: 100 }),
    queryFn: () => snapshotsApi.list(kbId, { page: 0, size: 100 }),
    enabled: Boolean(kbId),
  });
  const { data: runsPage, isLoading: runsLoading, error: runsError, refetch: refetchRuns } = useQuery({
    queryKey: queryKeys.evalRuns(kbId, { page: runPage, size: runSize }),
    queryFn: () => evalApi.listRuns({ kbId, page: runPage, size: runSize }),
    enabled: Boolean(kbId),
    refetchInterval: (query) => {
      const items = query.state.data?.items ?? [];
      return pollInterval(items.some((r) => r.status === 'RUNNING' || r.status === 'PENDING'), 3000);
    },
  });
  const { data: failedSamples } = useQuery({
    queryKey: queryKeys.failedSamples({ page: samplesPage, size: 10, kbId }),
    queryFn: () => evalApi.listFailedSamples({ page: samplesPage, size: 10, kbId }),
  });

  const serverRuns = useMemo(() => runsPage?.items ?? [], [runsPage]);
  const effectiveRunId = runId || serverRuns[0]?.id || kbEvals[0]?.runId || null;

  // 候选快照来自快照列表接口，再用最近的构建和发布记录补充。
  const snapshotOptions = useMemo(() => {
    const map = new Map<string, { value: string; label: string }>();
    for (const s of snapshotsPage?.items ?? []) {
      if (s.purged) continue;
      const gate = s.evalGate && typeof s.evalGate.passed === 'boolean' ? (s.evalGate.passed ? ' · 闸门通过' : ' · 闸门未通过') : '';
      map.set(s.id, {
        value: s.id,
        label: `${s.id}（${s.status}${gate} · 文档 ${s.docCount ?? '—'} / 切片 ${s.chunkCount ?? '—'}）`,
      });
    }
    (deploymentPage?.items ?? []).forEach((d) => {
      if (!map.has(d.snapshotId)) map.set(d.snapshotId, { value: d.snapshotId, label: d.snapshotId });
    });
    recentBuilds.filter((b) => b.kbId === kbId && b.snapshotId).forEach((b) => {
      const id = b.snapshotId as string;
      if (!map.has(id)) map.set(id, { value: id, label: id });
    });
    return Array.from(map.values());
  }, [snapshotsPage, deploymentPage, recentBuilds, kbId]);

  const { data: baselineRunsPage } = useQuery({
    queryKey: queryKeys.evalRuns(kbId, { page: 0, size: 100 }),
    queryFn: () => evalApi.listRuns({ kbId, page: 0, size: 100 }),
    enabled: Boolean(kbId) && runModalOpen,
  });
  const baselineOptions = useMemo(
    () =>
      (baselineRunsPage?.items ?? [])
        .filter((r) => r.status === 'SUCCEEDED' && r.id !== effectiveRunId)
        .map((r) => ({ value: r.id, label: `${r.id} · ${r.evalSetVersion} · ${formatDateTime(r.createdAt)}` })),
    [baselineRunsPage, effectiveRunId],
  );

  const runQuery = useQuery({
    queryKey: queryKeys.evalRun(effectiveRunId || 'none'),
    queryFn: () => evalApi.getRun(effectiveRunId as string),
    enabled: Boolean(effectiveRunId),
    refetchInterval: (query) => {
      const status = query.state.data?.status;
      return pollInterval(status === 'RUNNING' || status === 'PENDING', 2000);
    },
  });
  const run = runQuery.data;
  const reportQuery = useQuery({
    queryKey: queryKeys.evalReport(effectiveRunId || 'none'),
    queryFn: () => evalApi.getReport(effectiveRunId as string),
    enabled: Boolean(effectiveRunId) && run?.status === 'SUCCEEDED',
    staleTime: 10_000,
  });

  // 运行结束后刷新评测相关的 key（规范第 7 节的失效规则）
  const runStatus = run?.status;
  useEffect(() => {
    if (runStatus === 'SUCCEEDED' || runStatus === 'FAILED') {
      void queryClient.invalidateQueries({ queryKey: ['eval-run', effectiveRunId] });
    }
  }, [runStatus, effectiveRunId, queryClient]);

  const startMutation = useMutation({
    mutationFn: (values: { snapshotId?: string; evalSetVersion: string; baselineRunId?: string }) =>
      evalApi.startRun({
        kbId,
        snapshotId: values.snapshotId || undefined,
        evalSetVersion: values.evalSetVersion || 'v1',
        baselineRunId: values.baselineRunId || undefined,
      }),
    onSuccess: (res) => {
      void message.success('评测运行已提交，正在轮询状态');
      addRecentEval({
        runId: res.runId,
        kbId,
        snapshotId: runForm.getFieldValue('snapshotId'),
        baselineRunId: runForm.getFieldValue('baselineRunId'),
        createdAt: new Date().toISOString(),
      });
      setRunId(res.runId);
      setRunModalOpen(false);
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message),
  });

  const promoteMutation = useMutation({
    mutationFn: (ids?: string[]) => evalApi.promoteFailedSamples(ids),
    onSuccess: (created) => {
      void message.success(`已将失败样本转为 ${created.length} 道评测题`);
      setSelectedSampleIds([]);
      void queryClient.invalidateQueries({ queryKey: ['failed-samples'] });
      void queryClient.invalidateQueries({ queryKey: ['eval-questions'] });
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message),
  });

  const deleteQuestionMutation = useMutation({
    mutationFn: (id: string) => evalApi.deleteQuestion(id),
    onSuccess: () => {
      void message.success('评测题已删除');
      void queryClient.invalidateQueries({ queryKey: ['eval-questions'] });
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message),
  });

  const openCreateQuestion = () => {
    setEditingQuestion(null);
    setEditorOpen(true);
  };

  const openEditQuestion = (question: EvalQuestion) => {
    setEditingQuestion(question);
    setEditorOpen(true);
  };

  const confirmDeleteQuestion = (question: EvalQuestion) => {
    modal.confirm({
      title: `确认删除评测题 ${question.id}？`,
      content: `问题：${question.query}。删除后该题不再参与评测集与闸门计算（PUT /api/eval/questions/{id} 可修改，DELETE /api/eval/questions/{id} 删除）。`,
      okText: '删除',
      okButtonProps: { danger: true },
      onOk: async () => {
        await deleteQuestionMutation.mutateAsync(question.id);
      },
    });
  };

  const columns = [
    { title: 'ID', dataIndex: 'id', width: 160, render: (v: string) => <span className="mono" style={{ fontSize: 11 }}>{v}</span> },
    { title: '问题', dataIndex: 'query', width: 320, render: (v: string) => <Tooltip title={v}><span className="nowrap-ellipsis" style={{ maxWidth: 300 }}>{v}</span></Tooltip> },
    { title: '类别', dataIndex: 'category', width: 100, render: (v: string) => <Tag color={v === 'KEYWORD' ? 'blue' : v === 'RELATIONAL' ? 'purple' : 'cyan'}>{CATEGORY_LABELS[v] || v}</Tag> },
    { title: '期望文档', dataIndex: 'expectedDocIds', width: 180, render: (v: string[]) => (v && v.length > 0 ? v.slice(0, 2).map((d) => <Tag key={d}>{d.slice(0, 10)}</Tag>) : '—') },
    { title: '期望片段', dataIndex: 'expectedSnippet', width: 220, render: (v: string | null) => (v ? <Tooltip title={v}><span className="nowrap-ellipsis" style={{ maxWidth: 200 }}>{v}</span></Tooltip> : '—') },
    { title: '期望 chunk 数', dataIndex: 'expectedChunkIds', width: 110, render: (v: string[]) => (v ? v.length : 0) },
    { title: '版本', dataIndex: 'version', width: 70 },
    {
      title: '操作',
      key: 'actions',
      width: 140,
      render: (_: unknown, record: EvalQuestion) =>
        canWrite ? (
          <Space size={2}>
            <Button size="small" type="link" icon={<EditOutlined />} onClick={() => openEditQuestion(record)}>
              编辑
            </Button>
            <Button size="small" type="link" danger icon={<DeleteOutlined />} loading={deleteQuestionMutation.isPending} onClick={() => confirmDeleteQuestion(record)}>
              删除
            </Button>
          </Space>
        ) : (
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            只读
          </Typography.Text>
        ),
    },
  ];

  return (
    <div>
      <PageHeader
        title={`评测中心${kb ? ` · ${kb.name}` : ''}`}
        description="管理评测集、发起评测运行、查看带分子分母的对比报告、失败样本回流与报告导出。"
        breadcrumb={[{ title: '知识空间', to: '/kbs' }, { title: kb?.name || kbId, to: `/kbs/${kbId}/documents` }, { title: '评测中心' }]}
        extra={
          canWrite ? (
            <Button
              type="primary"
              icon={<PlayCircleOutlined />}
              onClick={() => {
                runForm.setFieldsValue({
                  snapshotId: undefined,
                  evalSetVersion: version,
                  baselineRunId: serverRuns.find((r) => r.status === 'SUCCEEDED')?.id ?? kbEvals[0]?.runId,
                });
                setRunModalOpen(true);
              }}
              data-testid="open-eval-run"
            >
              发起评测运行
            </Button>
          ) : null
        }
      />

      <Row gutter={[12, 12]}>
        <Col span={24}>
          <Card
            size="small"
            title="评测集管理"
            extra={
              <Space>
                <Input value={version} onChange={(e) => { setVersion(e.target.value || 'v1'); setQPage(0); }} style={{ width: 90 }} aria-label="评测集版本" prefix="版本" />
                {canWrite ? (
                  <>
                    <Button size="small" icon={<RobotOutlined />} onClick={() => setBulkOpen(true)} data-testid="open-bulk-generate">
                      批量生成题目
                    </Button>
                    <Button size="small" icon={<CloudUploadOutlined />} onClick={() => setImportOpen(true)}>
                      批量导入 JSONL
                    </Button>
                    <Button size="small" type="primary" icon={<PlusOutlined />} onClick={openCreateQuestion} data-testid="open-question-editor">
                      新增题目
                    </Button>
                  </>
                ) : null}
              </Space>
            }
          >
            <Alert
              type="info"
              showIcon
              style={{ marginBottom: 8 }}
              message="本知识空间评测题"
              description="仅显示当前知识空间自建的评测题；支持问题推荐切片、跨文档搜索、章节浏览、锚点预览与多文档提醒。评测题以叶子切片为期望：优先使用勾选的期望切片，其次用 (expected_doc_ids, expected_snippet) 解析，父块会自动归一到可检索子块。"
            />
            {qError ? (
              <ErrorState error={qError} onRetry={() => void refetchQuestions()} />
            ) : (
              <DataTable<EvalQuestion>
                tableKey="eval-questions"
                columns={columns}
                dataSource={questionPage?.items ?? []}
                rowKey="id"
                loading={qLoading}
                scroll={{ x: 1200 }}
                emptyText={
                  <EmptyState
                    title="该版本还没有评测题"
                    description="可以手动新增题目、批量导入 JSONL，或从失败样本一键回流。"
                    action={canWrite ? <Button type="primary" onClick={openCreateQuestion}>新增题目</Button> : undefined}
                  />
                }
                pagination={{
                  current: qPage + 1,
                  pageSize: qSize,
                  total: questionPage?.total ?? 0,
                  showSizeChanger: true,
                  pageSizeOptions: [10, 20, 50],
                  showTotal: (total) => `共 ${total} 题`,
                  onChange: (p, s) => { setQPage(p - 1); setQSize(s); },
                }}
              />
            )}
          </Card>
        </Col>

        <Col span={24}>
          <Card
            size="small"
            title="评测运行与对比报告"
            extra={
              <Space>
                <Input
                  style={{ width: 260 }}
                  placeholder="直接粘贴 runId 回车加载"
                  onPressEnter={(e) => {
                    const v = (e.target as HTMLInputElement).value.trim();
                    if (v) setRunId(v);
                  }}
                  aria-label="按 runId 加载"
                />
                <Button size="small" icon={<ReloadOutlined />} onClick={() => void refetchRuns()}>
                  刷新运行列表
                </Button>
              </Space>
            }
          >
            <Alert
              type="info"
              showIcon
              style={{ marginBottom: 8 }}
              message="运行记录说明"
              description="运行列表来自 GET /api/eval/runs?kbId（分页，运行中每 3 秒自动刷新）；点击任意运行查看详情与对比报告，也可粘贴任意 runId 加载。"
            />
            {runsError ? (
              <ErrorState error={runsError} onRetry={() => void refetchRuns()} compact />
            ) : (
              <Table<EvalRun>
                size="small"
                rowKey="id"
                loading={runsLoading}
                dataSource={serverRuns}
                style={{ marginBottom: 12 }}
                onRow={(record) => ({ onClick: () => setRunId(record.id), style: { cursor: 'pointer' } })}
                rowClassName={(record) => (record.id === effectiveRunId ? 'ant-table-row-selected' : '')}
                pagination={{
                  current: runPage + 1,
                  pageSize: runSize,
                  total: runsPage?.total ?? 0,
                  showSizeChanger: true,
                  pageSizeOptions: [10, 20, 50],
                  showTotal: (t) => `共 ${t} 次评测运行`,
                  onChange: (p, s) => {
                    setRunPage(p - 1);
                    setRunSize(s);
                  },
                }}
                columns={[
                  {
                    title: 'runId',
                    dataIndex: 'id',
                    width: 200,
                    render: (v: string) => <span className="mono" style={{ fontSize: 11 }}>{truncateText(v, 22)}</span>,
                  },
                  { title: '状态', dataIndex: 'status', width: 110, render: (v: string) => <StatusTag status={v} /> },
                  {
                    title: '快照',
                    dataIndex: 'snapshotId',
                    width: 170,
                    render: (v: string) => <span className="mono" style={{ fontSize: 11 }}>{truncateText(v, 16)}</span>,
                  },
                  { title: '评测集版本', dataIndex: 'evalSetVersion', width: 100 },
                  {
                    title: '基线 run',
                    dataIndex: 'baselineRunId',
                    width: 150,
                    render: (v: string | null) => (v ? <span className="mono" style={{ fontSize: 11 }}>{truncateText(v, 14)}</span> : '无基线'),
                  },
                  { title: '发起时间', dataIndex: 'createdAt', width: 165, render: (v: string) => formatDateTime(v) },
                  {
                    title: '操作',
                    key: 'actions',
                    width: 80,
                    render: (_, r) => (
                      <Button type="link" size="small" onClick={(e) => { e.stopPropagation(); setRunId(r.id); }}>
                        查看
                      </Button>
                    ),
                  },
                ]}
                locale={{ emptyText: <EmptyState title="还没有评测运行" description="发起一次评测运行后，运行记录会出现在这里。" /> }}
              />
            )}
            {!effectiveRunId ? (
              <EmptyState
                title="还没有选择评测运行"
                description="选择评测集版本与基线运行后发起；运行期间每 2 秒轮询状态，完成后自动加载报告。"
                action={canWrite ? <Button type="primary" onClick={() => setRunModalOpen(true)}>发起评测运行</Button> : undefined}
              />
            ) : runQuery.isLoading ? (
              <Typography.Text>加载运行状态…</Typography.Text>
            ) : runQuery.error ? (
              <ErrorState error={runQuery.error} onRetry={() => void runQuery.refetch()} />
            ) : run ? (
              <Space direction="vertical" size={12} style={{ width: '100%' }}>
                <Descriptions size="small" column={3} bordered>
                  <Descriptions.Item label="runId">
                    <CopyableText text={run.id} label=" runId" />
                  </Descriptions.Item>
                  <Descriptions.Item label="状态">
                    <StatusTag status={run.status} />
                  </Descriptions.Item>
                  <Descriptions.Item label="快照">{run.snapshotId}</Descriptions.Item>
                  <Descriptions.Item label="评测集版本">{run.evalSetVersion}</Descriptions.Item>
                  <Descriptions.Item label="基线 run">{run.baselineRunId || '无基线'}</Descriptions.Item>
                  <Descriptions.Item label="完成时间">{formatDateTime(run.finishedAt)}</Descriptions.Item>
                </Descriptions>
                {run.status === 'RUNNING' || run.status === 'PENDING' ? (
                  <Alert type="info" showIcon message="评测运行中，每 2 秒自动轮询（页面不可见时暂停）" />
                ) : null}
                {run.status === 'FAILED' ? <Alert type="error" showIcon message="评测运行失败" /> : null}
                {run.status === 'SUCCEEDED' ? (
                  reportQuery.isLoading ? (
                    <Typography.Text>加载评测报告…</Typography.Text>
                  ) : reportQuery.error ? (
                    <ErrorState error={reportQuery.error} onRetry={() => void reportQuery.refetch()} />
                  ) : reportQuery.data ? (
                    <ReportView report={reportQuery.data} runId={run.id} />
                  ) : null
                ) : null}
              </Space>
            ) : null}
          </Card>
        </Col>

        <Col span={24}>
          <Card
            size="small"
            title="失败样本回流（V-08）"
            extra={
              canWrite ? (
                <Space>
                  <Button
                    size="small"
                    loading={promoteMutation.isPending}
                    disabled={selectedSampleIds.length === 0}
                    onClick={() => {
                      const ids = selectedSampleIds.map(String);
                      modal.confirm({
                        title: `确认将选中的 ${ids.length} 条失败样本转为评测题？`,
                        content: '仅转换勾选且尚未转正的样本（POST /api/eval/failed-samples/promote { ids }）；已转正样本会被忽略。',
                        okText: '转换选中样本',
                        onOk: async () => {
                          await promoteMutation.mutateAsync(ids);
                        },
                      });
                    }}
                  >
                    将选中样本转为评测题（{selectedSampleIds.length}）
                  </Button>
                  <Button
                    size="small"
                    type="primary"
                    loading={promoteMutation.isPending}
                    disabled={(failedSamples?.items ?? []).length === 0}
                    onClick={() =>
                      modal.confirm({
                        title: '确认将本知识空间全部未转正失败样本转为评测题？',
                        content: `将一次性把本知识空间所有未转正样本转为评测题（列表已按当前知识空间过滤，当前页可见 ${failedSamples?.items?.length ?? 0} 条）。`,
                        okText: '一键转题',
                        onOk: async () => {
                          await promoteMutation.mutateAsync(undefined);
                        },
                      })
                    }
                  >
                    一键转为全部评测题
                  </Button>
                </Space>
              ) : null
            }
          >
            <Table
              size="small"
              rowKey="id"
              loading={!failedSamples}
              dataSource={failedSamples?.items ?? []}
              rowSelection={{
                selectedRowKeys: selectedSampleIds,
                onChange: setSelectedSampleIds,
                getCheckboxProps: (r) => ({ disabled: Boolean(r.promoted_question_id) }),
              }}
              pagination={{
                current: samplesPage + 1,
                pageSize: 10,
                total: failedSamples?.total ?? 0,
                onChange: (p) => setSamplesPage(p - 1),
                showTotal: (t) => `共 ${t} 条失败样本`,
              }}
              columns={[
                { title: '问题', dataIndex: 'query', width: 260, render: (v: string) => <Tooltip title={v}><span className="nowrap-ellipsis" style={{ maxWidth: 240 }}>{v}</span></Tooltip> },
                { title: '实际回答', dataIndex: 'answer', width: 260, render: (v: string | null) => (v ? <Tooltip title={v}><span className="nowrap-ellipsis" style={{ maxWidth: 240 }}>{v}</span></Tooltip> : '—') },
                { title: '原因', dataIndex: 'reason', width: 160 },
                { title: '时间', dataIndex: 'created_at', width: 160, render: (v: string) => formatDateTime(v) },
                { title: '已转题', dataIndex: 'promoted_question_id', width: 120, render: (v: string | null) => (v ? <Tag color="green">已转题</Tag> : <Tag>未转题</Tag>) },
              ]}
            />
          </Card>
        </Col>
      </Row>

      <QuestionEditorModal
        open={editorOpen}
        kbId={kbId}
        version={version}
        editing={editingQuestion}
        onClose={() => {
          setEditorOpen(false);
          setEditingQuestion(null);
        }}
        onSaved={() => {
          setEditorOpen(false);
          setEditingQuestion(null);
          void queryClient.invalidateQueries({ queryKey: ['eval-questions'] });
        }}
      />

      <BulkGenerateModal
        open={bulkOpen}
        kbId={kbId}
        version={version}
        onClose={() => setBulkOpen(false)}
        onSaved={() => {
          void queryClient.invalidateQueries({ queryKey: ['eval-questions'] });
        }}
      />

      <ImportQuestionsModal
        open={importOpen}
        kbId={kbId}
        version={version}
        onClose={() => setImportOpen(false)}
        onImported={() => {
          void queryClient.invalidateQueries({ queryKey: ['eval-questions'] });
        }}
      />

      <Modal
        title="发起评测运行"
        open={runModalOpen}
        onCancel={() => setRunModalOpen(false)}
        onOk={() => runForm.submit()}
        confirmLoading={startMutation.isPending}
        okText="发起运行"
        destroyOnHidden
      >
        <Form form={runForm} layout="vertical" initialValues={{ evalSetVersion: version }} onFinish={(values) => startMutation.mutate(values)}>
          <Form.Item label="被测快照（snapshotId）" name="snapshotId" extra="留空时后端自动选择该知识空间最新可用快照；候选来自快照列表（GET /api/kbs/{kbId}/snapshots）与发布记录">
            <Select allowClear showSearch options={snapshotOptions} placeholder="自动选择最新可用快照" />
          </Form.Item>
          <Form.Item label="评测集版本" name="evalSetVersion" rules={[{ required: true, message: '请输入评测集版本' }]}>
            <Input />
          </Form.Item>
          <Form.Item label="基线运行（baselineRunId，可选）" name="baselineRunId" extra="选择历史运行作为基线以生成回归对比矩阵与误报条数">
            <Select allowClear showSearch optionFilterProp="label" options={baselineOptions} placeholder="不指定则后端自动选择最近基线" />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
