import { useEffect, useMemo, useState } from 'react';
import {
  Alert,
  App,
  Button,
  Card,
  Checkbox,
  Col,
  Descriptions,
  Empty,
  Form,
  InputNumber,
  Modal,
  Row,
  Select,
  Slider,
  Space,
  Tag,
  Timeline,
  Typography,
} from 'antd';
import {
  CheckCircleOutlined,
  PauseCircleOutlined,
  PlayCircleOutlined,
  RocketOutlined,
  RollbackOutlined,
  ThunderboltOutlined,
} from '@ant-design/icons';
import { useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import { useParams, useSearchParams } from 'react-router-dom';
import { ApiError } from '@/api/client';
import { DEPLOYMENT_STATUS_LABELS, errorMessage } from '@/api/dictionaries';
import { buildsApi } from '@/api/endpoints/builds';
import { deploymentsApi } from '@/api/endpoints/deployments';
import { kbApi } from '@/api/endpoints/kb';
import { snapshotsApi } from '@/api/endpoints/snapshots';
import { ErrorState } from '@/components/common/ErrorState';
import { JsonBlock } from '@/components/common/JsonBlock';
import { LoadingBlock } from '@/components/common/LoadingBlock';
import { PageHeader } from '@/components/common/PageHeader';
import { StatusTag } from '@/components/common/StatusTag';
import { usePermission } from '@/hooks/usePermission';
import { useAppStore } from '@/stores/app';
import { formatDateTime, formatRate, truncateText } from '@/utils/format';
import { queryKeys } from '@/utils/queryKeys';

interface GateThresholds {
  minHitRate: number;
  maxAvgLatencyMs: number;
  minCitationAccuracy: number;
  maxNegativeFeedbackRate: number;
}

/** Mirrors kb.deploy.* defaults in application.yml (gray evaluation thresholds). */
/** Fallback mirrors kb.deploy.* defaults; the live values are loaded from GET /api/deployments/gray-thresholds. */
const FALLBACK_GRAY_THRESHOLDS: GateThresholds = {
  minHitRate: 0.8,
  maxAvgLatencyMs: 8000,
  minCitationAccuracy: 0.85,
  maxNegativeFeedbackRate: 0.1,
};

function rateValue(metrics: Record<string, unknown> | null | undefined, key: string): number | undefined {
  const raw = metrics?.[key];
  if (typeof raw === 'number') return raw;
  if (raw && typeof raw === 'object' && 'value' in raw) {
    const value = (raw as { value?: unknown }).value;
    return typeof value === 'number' ? value : undefined;
  }
  return undefined;
}

interface GrayCard {
  key: string;
  label: string;
  value: number | undefined;
  display: string;
  thresholdText: string;
  ok: boolean | undefined;
}

function grayCards(metrics: Record<string, unknown> | null | undefined, thresholds: GateThresholds = FALLBACK_GRAY_THRESHOLDS): GrayCard[] {
  const hit = rateValue(metrics, 'retrievalHitRate');
  const latency = typeof metrics?.avgLatencyMs === 'number' ? (metrics.avgLatencyMs as number) : undefined;
  const citation = rateValue(metrics, 'citationAccuracy');
  const negative = rateValue(metrics, 'negativeFeedbackRate');
  return [
    {
      key: 'hitRate',
      label: '检索命中率',
      value: hit,
      display: hit === undefined ? '暂无' : formatRate(hit),
      thresholdText: `≥ ${thresholds.minHitRate}`,
      ok: hit === undefined ? undefined : hit >= thresholds.minHitRate,
    },
    {
      key: 'latency',
      label: '平均回答延迟',
      value: latency,
      display: latency === undefined ? '暂无' : `${latency.toFixed(1)} ms`,
      thresholdText: `≤ ${thresholds.maxAvgLatencyMs} ms`,
      ok: latency === undefined ? undefined : latency <= thresholds.maxAvgLatencyMs,
    },
    {
      key: 'citation',
      label: '引用准确率',
      value: citation,
      display: citation === undefined ? '暂无' : formatRate(citation),
      thresholdText: `≥ ${thresholds.minCitationAccuracy}`,
      ok: citation === undefined ? undefined : citation >= thresholds.minCitationAccuracy,
    },
    {
      key: 'negative',
      label: '负反馈率',
      value: negative,
      display: negative === undefined ? '暂无' : formatRate(negative),
      thresholdText: `≤ ${thresholds.maxNegativeFeedbackRate}`,
      ok: negative === undefined ? undefined : negative <= thresholds.maxNegativeFeedbackRate,
    },
  ];
}

/** Deployment page (F-DEP-01..06): publish, gate, history, rollback, gray control and gray metrics. */
export default function DeploymentsPage() {
  const { kbId = '' } = useParams();
  const queryClient = useQueryClient();
  const { message, modal } = App.useApp();
  const [searchParams] = useSearchParams();
  const canWrite = usePermission('deploy:write');
  const recentBuilds = useAppStore((s) => s.recentBuilds);

  const [publishOpen, setPublishOpen] = useState(false);
  const [rollbackTo, setRollbackTo] = useState<string | undefined>();
  const [grayTarget, setGrayTarget] = useState<{ id: string; grayRatio: number; dualRun: boolean } | null>(null);
  const [grayRatio, setGrayRatio] = useState(10);
  const [grayDualRun, setGrayDualRun] = useState(false);
  const [publishForm] = Form.useForm<{ snapshotId: string; grayRatio: number; dualRun: boolean }>();
  const selectedSnapshot = Form.useWatch('snapshotId', publishForm);
  const selectedGrayRatio = Form.useWatch('grayRatio', publishForm);

  const { data: kb } = useQuery({ queryKey: queryKeys.kb(kbId), queryFn: () => kbApi.get(kbId), enabled: Boolean(kbId) });
  const { data: grayThresholds } = useQuery({
    queryKey: queryKeys.grayThresholds(),
    queryFn: () => deploymentsApi.grayThresholds(),
    staleTime: 300_000,
  });
  const grayThresholdValues: GateThresholds = grayThresholds
    ? {
        minHitRate: grayThresholds.minHitRate,
        maxAvgLatencyMs: grayThresholds.maxAvgLatencyMs,
        minCitationAccuracy: grayThresholds.minCitationAccuracy,
        maxNegativeFeedbackRate: grayThresholds.maxNegativeFeedbackRate,
      }
    : FALLBACK_GRAY_THRESHOLDS;
  const { data: page, isLoading, error, refetch } = useQuery({
    queryKey: queryKeys.deployments(kbId, { page: 0, size: 100 }),
    queryFn: () => kbApi.deployments(kbId, { page: 0, size: 100 }),
    enabled: Boolean(kbId),
    refetchInterval: (query) => {
      const items = query.state.data?.items ?? [];
      return items.some((d) => d.status === 'GRAYING') ? 5000 : false;
    },
  });
  const deployments = page?.items ?? [];
  const { data: snapshotsPage } = useQuery({
    queryKey: queryKeys.snapshots(kbId, { page: 0, size: 100 }),
    queryFn: () => snapshotsApi.list(kbId, { page: 0, size: 100 }),
    enabled: Boolean(kbId),
  });
  const active = deployments.find((d) => d.status === 'ACTIVE');
  const graying = deployments.find((d) => d.status === 'GRAYING');
  const paused = deployments.find((d) => d.status === 'PAUSED');
  // The backend returns 409 BUILD_STATE_INVALID ("当前没有双跑中的灰度发布") when no dual-run gray deployment exists,
  // so the coverage endpoint is only queried while a dual-run gray/paused deployment is present.
  const hasDualRunDeployment = deployments.some((d) => (d.status === 'GRAYING' || d.status === 'PAUSED') && d.dualRun);
  const { data: dualRun } = useQuery({
    queryKey: queryKeys.dualRun(kbId),
    queryFn: () => deploymentsApi.dualRunCoverage(kbId),
    enabled: Boolean(kbId) && hasDualRunDeployment,
  });

  const kbRecent = useMemo(() => recentBuilds.filter((b) => b.kbId === kbId), [recentBuilds, kbId]);
  const recentTaskQueries = useQueries({
    queries: kbRecent.slice(0, 8).map((ref) => ({
      queryKey: queryKeys.build(ref.taskId),
      queryFn: () => buildsApi.get(ref.taskId),
      staleTime: 5_000,
    })),
  });

  const snapshotOptions = useMemo(() => {
    const map = new Map<string, { value: string; label: string; gatePassed?: boolean; reason?: string; usable?: boolean }>();
    for (const snap of snapshotsPage?.items ?? []) {
      if (snap.purged) continue;
      const gate = snap.evalGate && typeof snap.evalGate === 'object' ? (snap.evalGate as Record<string, unknown>) : null;
      const gatePassed = gate && typeof gate.passed === 'boolean' ? gate.passed : snap.status === 'REJECTED' ? false : undefined;
      const gateSkipped = gate?.skipped === true;
      const reasons = gate && Array.isArray(gate.reasons) ? (gate.reasons as string[]).join('; ') : '';
      const usable = !['BUILDING', 'FAILED', 'REJECTED', 'PURGED'].includes(snap.status) && gatePassed !== false;
      map.set(snap.id, {
        value: snap.id,
        label: `快照 ${truncateText(snap.id, 12)}（${snap.status}${gateSkipped ? ' · 闸门跳过（未评测）' : gatePassed === undefined ? '' : gatePassed ? ' · 闸门通过' : ' · 闸门未通过'}）`,
        gatePassed,
        reason: reasons || (usable ? undefined : `快照状态为 ${snap.status}，不可发布或回滚`),
        usable,
      });
    }
    for (const dep of deployments) {
      map.set(dep.snapshotId, {
        value: dep.snapshotId,
        label: `快照 ${truncateText(dep.snapshotId, 12)}（v${dep.version} · ${DEPLOYMENT_STATUS_LABELS[dep.status] || dep.status}）`,
        usable: true,
      });
    }
    kbRecent.forEach((ref, index) => {
      const task = recentTaskQueries[index]?.data;
      const snapshotId = ref.snapshotId || task?.snapshotId;
      if (!snapshotId) return;
      const stageData = (task?.checkpoint?.stageData ?? {}) as Record<string, Record<string, unknown>>;
      const evalInfo = stageData.eval as { passed?: boolean; reason?: string | null } | undefined;
      const gatePassed = evalInfo ? evalInfo.passed === true : undefined;
      map.set(snapshotId, {
        value: snapshotId,
        label: `快照 ${truncateText(snapshotId, 12)}（本会话构建 · ${task?.status ?? '…'}${evalInfo ? (gatePassed ? ' · 闸门通过' : ' · 闸门未通过') : ''}）`,
        gatePassed,
        reason: evalInfo?.reason ?? undefined,
        usable: task?.status === 'SUCCEEDED' && gatePassed !== false,
      });
    });
    const paramSnapshot = searchParams.get('snapshot');
    if (paramSnapshot && !map.has(paramSnapshot)) {
      map.set(paramSnapshot, { value: paramSnapshot, label: `快照 ${truncateText(paramSnapshot, 12)}（来自页面参数）` });
    }
    return Array.from(map.values());
  }, [deployments, snapshotsPage, kbRecent, recentTaskQueries, searchParams]);

  useEffect(() => {
    const paramSnapshot = searchParams.get('snapshot');
    if (paramSnapshot && publishOpen && !publishForm.getFieldValue('snapshotId')) {
      publishForm.setFieldsValue({ snapshotId: paramSnapshot });
    }
  }, [searchParams, publishOpen, publishForm]);

  const selectedOption = snapshotOptions.find((o) => o.value === selectedSnapshot);
  const gateFailed = selectedOption?.gatePassed === false;
  const selectedUnusable = selectedOption?.usable === false;
  const publishOptions = snapshotOptions.filter((o) => o.usable !== false);
  const rollbackOptions = publishOptions;

  const invalidateAfterRelease = () => {
    void queryClient.invalidateQueries({ queryKey: ['deployments', kbId] });
    void queryClient.invalidateQueries({ queryKey: ['search'] });
    void queryClient.invalidateQueries({ queryKey: ['conversation'] });
    void queryClient.invalidateQueries({ queryKey: ['metrics'] });
    void queryClient.invalidateQueries({ queryKey: ['dual-run', kbId] });
    void queryClient.invalidateQueries({ queryKey: ['builds', kbId] });
    void queryClient.invalidateQueries({ queryKey: ['snapshots', kbId] });
  };

  const publishMutation = useMutation({
    mutationFn: (values: { snapshotId: string; grayRatio: number; dualRun: boolean }) =>
      deploymentsApi.publish({
        kbId,
        snapshotId: values.snapshotId,
        grayRatio: values.grayRatio > 0 ? values.grayRatio : undefined,
        dualRun: values.dualRun || undefined,
      }),
    onSuccess: (dep) => {
      void message.success(dep.status === 'GRAYING' ? `灰度发布已创建（${dep.grayRatio}%）` : `发布成功，版本 v${dep.version} 已生效`);
      setPublishOpen(false);
      invalidateAfterRelease();
    },
    onError: (err: ApiError | Error) => {
      if (err instanceof ApiError && err.code === 'EVAL_GATE_FAILED') {
        void message.error('评测闸门未通过：快照被标记为 REJECTED，不可发布');
      } else if (err instanceof ApiError) {
        void message.error(errorMessage(err.code, err.message));
      } else {
        void message.error(err.message || '发布失败');
      }
    },
  });

  const rollbackMutation = useMutation({
    mutationFn: (payload: { depId: string; targetSnapshotId?: string }) => deploymentsApi.rollback(payload.depId, payload.targetSnapshotId),
    onSuccess: (dep) => {
      void message.success(`已回滚，新生效版本 v${dep.version} 指向快照 ${truncateText(dep.snapshotId, 12)}`);
      setRollbackTo(undefined);
      invalidateAfterRelease();
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message),
  });

  const grayMutation = useMutation({
    mutationFn: (payload: { id: string; grayRatio: number; dualRun: boolean }) =>
      deploymentsApi.setGray(payload.id, payload.grayRatio, payload.dualRun),
    onSuccess: () => {
      void message.success('灰度配置已更新');
      setGrayTarget(null);
      invalidateAfterRelease();
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message),
  });

  const actionMutation = useMutation({
    mutationFn: async (payload: { kind: 'pause' | 'resume' | 'promote'; id: string }) => {
      if (payload.kind === 'pause') return deploymentsApi.pause(payload.id);
      if (payload.kind === 'resume') return deploymentsApi.resume(payload.id);
      return deploymentsApi.promote(payload.id);
    },
    onSuccess: (dep, payload) => {
      const label = payload.kind === 'pause' ? '已暂停灰度' : payload.kind === 'resume' ? '已恢复灰度' : '已结束灰度并转全量';
      void message.success(label);
      invalidateAfterRelease();
      void dep;
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message),
  });

  const confirmRollback = (depId: string, snapshotId: string) => {
    const others = rollbackOptions.filter((o) => o.value !== snapshotId);
    modal.confirm({
      title: '确认回滚？',
      width: 560,
      content: (
        <Space direction="vertical" style={{ width: '100%' }}>
          <Typography.Paragraph>
            回滚不会删除历史记录：后端会新建一条 ACTIVE deployment 指向所选历史快照，并把当前记录置为 ROLLED_BACK；发布与回滚会切换索引别名并清理受影响知识空间的查询级与片段级缓存，旧版本缓存不再命中。
          </Typography.Paragraph>
          <Typography.Paragraph>当前记录快照：{snapshotId}</Typography.Paragraph>
          <Select
            allowClear
            style={{ width: '100%' }}
            placeholder="可选：指定回滚到的历史快照（留空则由后端回滚到上一个生效快照）"
            value={rollbackTo}
            options={others.map((o) => ({ value: o.value, label: o.label }))}
            onChange={setRollbackTo}
          />
        </Space>
      ),
      okText: '确认回滚',
      okButtonProps: { danger: true },
      onOk: async () => {
        await rollbackMutation.mutateAsync({ depId, targetSnapshotId: rollbackTo });
      },
    });
  };

  if (isLoading) return <LoadingBlock rows={8} />;
  if (error) return <ErrorState error={error} onRetry={() => void refetch()} />;

  const grayDeployment = graying ?? paused;
  const grayMetricCards = grayDeployment ? grayCards(grayDeployment.grayMetrics as Record<string, unknown> | null, grayThresholdValues) : [];
  const breach = grayMetricCards.some((c) => c.ok === false);

  return (
    <div>
      <PageHeader
        title={`发布管理${kb ? ` · ${kb.name}` : ''}`}
        description="选择快照发布（全量或灰度）、查看评测闸门、回滚历史版本并监控灰度四项指标。"
        breadcrumb={[{ title: '知识空间', to: '/kbs' }, { title: kb?.name || kbId, to: `/kbs/${kbId}/documents` }, { title: '发布管理' }]}
        extra={
          canWrite ? (
            <Button
              type="primary"
              icon={<RocketOutlined />}
              onClick={() => {
                publishForm.setFieldsValue({ snapshotId: searchParams.get('snapshot') || undefined, grayRatio: 0, dualRun: false });
                setPublishOpen(true);
              }}
              data-testid="open-publish"
            >
              发布快照
            </Button>
          ) : null
        }
      />

      <Row gutter={[12, 12]}>
        <Col span={12}>
          <Card size="small" title="当前生效版本" className="full-height-card">
            {active ? (
              <Descriptions size="small" column={1} bordered>
                <Descriptions.Item label="部署 ID">{active.id}</Descriptions.Item>
                <Descriptions.Item label="版本">v{active.version}</Descriptions.Item>
                <Descriptions.Item label="快照">
                  <span className="mono">{active.snapshotId}</span>
                </Descriptions.Item>
                <Descriptions.Item label="操作人">{active.operator || '—'}</Descriptions.Item>
                <Descriptions.Item label="生效时间">{formatDateTime(active.activatedAt)}</Descriptions.Item>
              </Descriptions>
            ) : (
              <Empty description="尚未发布任何快照" />
            )}
          </Card>
        </Col>
        <Col span={12}>
          <Card size="small" title="灰度 / 暂停中的发布" className="full-height-card">
            {grayDeployment ? (
              <Descriptions size="small" column={1} bordered>
                <Descriptions.Item label="部署 ID">{grayDeployment.id}</Descriptions.Item>
                <Descriptions.Item label="状态">
                  <StatusTag status={grayDeployment.status} labels={DEPLOYMENT_STATUS_LABELS} />
                </Descriptions.Item>
                <Descriptions.Item label="快照">
                  <span className="mono">{grayDeployment.snapshotId}</span>
                </Descriptions.Item>
                <Descriptions.Item label="灰度比例">{grayDeployment.grayRatio}%</Descriptions.Item>
                <Descriptions.Item label="双跑模式">{grayDeployment.dualRun ? '开启（新索引只写影子结果）' : '关闭'}</Descriptions.Item>
                {grayDeployment.pausedAt ? <Descriptions.Item label="暂停时间">{formatDateTime(grayDeployment.pausedAt)}</Descriptions.Item> : null}
              </Descriptions>
            ) : (
              <Empty description="当前没有灰度或暂停中的发布" />
            )}
          </Card>
        </Col>

        {grayDeployment ? (
          <Col span={24}>
            <Card
              size="small"
              title="灰度指标（F-DEP-06）"
              extra={<Typography.Text type="secondary">评估窗口：{String((grayDeployment.grayMetrics as Record<string, unknown> | null)?.windowSeconds ?? grayThresholds?.windowSeconds ?? 900)} 秒 · 最近评估：{formatDateTime((grayDeployment.grayMetrics as Record<string, unknown> | null)?.evaluatedAt as string | undefined)}</Typography.Text>}
            >
              {breach || (grayDeployment.grayMetrics as Record<string, unknown> | null)?.triggered === true ? (
                <Alert
                  type="warning"
                  showIcon
                  style={{ marginBottom: 10 }}
                  message="指标越限，建议暂停灰度"
                  description={`触发原因：${Array.isArray((grayDeployment.grayMetrics as Record<string, unknown> | null)?.reasons) ? ((grayDeployment.grayMetrics as Record<string, unknown>).reasons as string[]).join(', ') : '存在越限指标'}；后端在灰度评估中触发阈值时会自动将 deployment 置为 PAUSED。`}
                />
              ) : null}
              <Row gutter={12}>
                {grayMetricCards.map((card) => (
                  <Col span={6} key={card.key}>
                    <Card size="small" style={{ borderColor: card.ok === false ? '#ff4d4f' : undefined }}>
                      <Typography.Text type="secondary">{card.label}</Typography.Text>
                      <div className="metric-card-value" style={{ color: card.ok === false ? '#ff4d4f' : undefined, fontSize: 20 }}>
                        {card.display}
                      </div>
                      <Space size={6}>
                        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                          阈值 {card.thresholdText}
                        </Typography.Text>
                        <Tag color={card.ok === undefined ? 'default' : card.ok ? 'green' : 'red'}>
                          {card.ok === undefined ? '暂无数据' : card.ok ? '达标' : '越限'}
                        </Tag>
                      </Space>
                    </Card>
                  </Col>
                ))}
              </Row>
              {canWrite ? (
                <Space style={{ marginTop: 12 }} wrap>
                  {grayDeployment.status === 'GRAYING' ? (
                    <>
                      <Button
                        icon={<ThunderboltOutlined />}
                        onClick={() => {
                          setGrayTarget({ id: grayDeployment.id, grayRatio: grayDeployment.grayRatio, dualRun: grayDeployment.dualRun });
                          setGrayRatio(grayDeployment.grayRatio);
                          setGrayDualRun(grayDeployment.dualRun);
                        }}
                      >
                        调整灰度比例
                      </Button>
                      <Button icon={<PauseCircleOutlined />} loading={actionMutation.isPending} onClick={() => actionMutation.mutate({ kind: 'pause', id: grayDeployment.id })}>
                        暂停灰度
                      </Button>
                    </>
                  ) : (
                    <Button icon={<PlayCircleOutlined />} loading={actionMutation.isPending} onClick={() => actionMutation.mutate({ kind: 'resume', id: grayDeployment.id })}>
                      恢复灰度
                    </Button>
                  )}
                  <Button
                    type="primary"
                    icon={<CheckCircleOutlined />}
                    loading={actionMutation.isPending}
                    onClick={() =>
                      modal.confirm({
                        title: '确认结束灰度并转全量？',
                        content: '转正后该版本成为 ACTIVE，原生效版本被置为 SUPERSEDED，全部流量切换到新快照。',
                        okText: '转全量',
                        onOk: async () => {
                          await actionMutation.mutateAsync({ kind: 'promote', id: grayDeployment.id });
                        },
                      })
                    }
                  >
                    结束灰度并转全量
                  </Button>
                  <Button danger icon={<RollbackOutlined />} onClick={() => confirmRollback(grayDeployment.id, grayDeployment.snapshotId)}>
                    回滚
                  </Button>
                </Space>
              ) : null}
            </Card>
          </Col>
        ) : null}

        <Col span={24}>
          <Card size="small" title="发布历史（时间线）">
            {deployments.length === 0 ? (
              <Empty description="暂无发布记录" />
            ) : (
              <div className="timeline-vertical">
                <Timeline
                  items={deployments.map((dep) => ({
                    color: dep.status === 'ACTIVE' ? 'green' : dep.status === 'GRAYING' ? 'orange' : dep.status === 'PAUSED' ? 'red' : 'gray',
                    children: (
                      <div style={{ marginBottom: 8 }}>
                        <Space wrap>
                          <Typography.Text strong>v{dep.version}</Typography.Text>
                          <StatusTag status={dep.status} labels={DEPLOYMENT_STATUS_LABELS} />
                          {dep.id === active?.id ? <Tag color="green">当前生效</Tag> : null}
                          {dep.grayRatio > 0 ? <Tag>灰度 {dep.grayRatio}%</Tag> : null}
                          {dep.dualRun ? <Tag>双跑</Tag> : null}
                          <Typography.Text type="secondary">{formatDateTime(dep.createdAt)}</Typography.Text>
                          <Typography.Text type="secondary">操作人：{dep.operator || '—'}</Typography.Text>
                        </Space>
                        <div className="mono" style={{ marginTop: 2 }}>
                          快照：{dep.snapshotId}
                          {dep.activatedAt ? ` · 生效 ${formatDateTime(dep.activatedAt)}` : ''}
                          {dep.rolledBackAt ? ` · 回滚 ${formatDateTime(dep.rolledBackAt)}` : ''}
                        </div>
                        {canWrite && (dep.status === 'ACTIVE' || dep.status === 'GRAYING' || dep.status === 'PAUSED') ? (
                          <Space size={4} style={{ marginTop: 4 }}>
                            {dep.status === 'ACTIVE' ? (
                              <Button size="small" danger icon={<RollbackOutlined />} onClick={() => confirmRollback(dep.id, dep.snapshotId)}>
                                回滚此版本
                              </Button>
                            ) : null}
                            {dep.status === 'GRAYING' ? (
                              <Button
                                size="small"
                                icon={<ThunderboltOutlined />}
                                onClick={() => {
                                  setGrayTarget({ id: dep.id, grayRatio: dep.grayRatio, dualRun: dep.dualRun });
                                  setGrayRatio(dep.grayRatio);
                                  setGrayDualRun(dep.dualRun);
                                }}
                              >
                                调整灰度
                              </Button>
                            ) : null}
                          </Space>
                        ) : null}
                      </div>
                    ),
                  }))}
                />
              </div>
            )}
          </Card>
        </Col>

        <Col span={24}>
          <Card size="small" title="双跑覆盖率（GET /api/deployments/dual-run-coverage）">
            {hasDualRunDeployment ? (
              <JsonBlock value={dualRun ?? {}} maxHeight={180} />
            ) : (
              <Typography.Text type="secondary">当前没有开启双跑的灰度发布：后端对无灰度双跑的场景返回 409 BUILD_STATE_INVALID，前端仅在存在双跑灰度时请求该接口。</Typography.Text>
            )}
          </Card>
        </Col>
      </Row>

      <Modal
        title="发布快照"
        open={publishOpen}
        onCancel={() => setPublishOpen(false)}
        onOk={() => publishForm.submit()}
        confirmLoading={publishMutation.isPending}
        okText={selectedGrayRatio && selectedGrayRatio > 0 ? '发起灰度发布' : '确认发布'}
        okButtonProps={{ disabled: gateFailed || selectedUnusable }}
        width={640}
        destroyOnHidden
      >
        <Form
          form={publishForm}
          layout="vertical"
          initialValues={{ grayRatio: 0, dualRun: false }}
          onFinish={(values) =>
            modal.confirm({
              title: values.grayRatio > 0 ? `确认灰度发布 ${values.grayRatio}%？` : '确认全量发布？',
              content: (
                <div>
                  <p>快照：{values.snapshotId}</p>
                  <p>
                    影响范围：{values.grayRatio > 0 ? `约 ${values.grayRatio}% 的请求将按 hash(actor_id + kb_id) % 100 路由到新快照；原生效版本保持。` : '全部流量切换到该快照，原生效版本置为 SUPERSEDED。'}
                  </p>
                  <p>发布只切换 deployment 指针与索引别名，并清理该知识空间的查询级与片段级缓存。</p>
                  {values.dualRun ? <p>双跑模式：新索引只写影子结果并记录对比指标，响应仍来自旧索引。</p> : null}
                </div>
              ),
              okText: '确认发布',
              onOk: async () => {
                await publishMutation.mutateAsync(values);
              },
            })
          }
        >
          <Form.Item label="快照" name="snapshotId" rules={[{ required: true, message: '请选择要发布的快照' }]}>
            <Select
              showSearch
              placeholder="选择已通过评测闸门的快照"
              options={publishOptions}
              data-testid="publish-snapshot-select"
              notFoundContent="暂无可选快照：请先在构建页完成一次构建，或在 URL 中带上 ?snapshot=xxx"
            />
          </Form.Item>
          {gateFailed || selectedUnusable ? (
            <Alert
              type="error"
              showIcon
              style={{ marginBottom: 12 }}
              message={gateFailed ? '该快照未通过评测闸门，发布按钮已禁用' : '该快照当前不可发布'}
              description={
                <div>
                  <div>原因：{selectedOption?.reason || '评测指标未达阈值'}</div>
                  <div>仅 VALIDATED / PUBLISHED / ROLLED_BACK 且未清理、未通过闸门的快照会出现在可选列表中；后端仍会做最终校验（REJECTED 返回 422 EVAL_GATE_FAILED）。</div>
                </div>
              }
            />
          ) : (
            <Alert
              type="info"
              showIcon
              style={{ marginBottom: 12 }}
              message="评测闸门与快照状态已预校验"
              description="候选列表来自快照列表接口（含状态与 evalGate，已过滤 BUILDING/FAILED/REJECTED/已清理快照）；后端在发布时会再次校验闸门与状态。"
            />
          )}
          <Form.Item label="灰度比例（0 表示全量发布）" name="grayRatio">
            <InputNumber min={0} max={100} style={{ width: 160 }} suffix="%" />
          </Form.Item>
          <Form.Item name="dualRun" valuePropName="checked">
            <Checkbox>双跑模式（仅灰度时生效，新索引只写影子结果）</Checkbox>
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        title="调整灰度比例"
        open={grayTarget !== null}
        onCancel={() => setGrayTarget(null)}
        onOk={() => grayTarget && grayMutation.mutate({ id: grayTarget.id, grayRatio, dualRun: grayDualRun })}
        confirmLoading={grayMutation.isPending}
        okText="保存"
        destroyOnHidden
      >
        <Typography.Paragraph>
          灰度路由：按 hash(actor_id + kb_id) % 100 &lt; gray_ratio 命中灰度。当前比例：{grayTarget?.grayRatio}%
        </Typography.Paragraph>
        <Slider min={0} max={100} value={grayRatio} onChange={setGrayRatio} marks={{ 0: '0%', 50: '50%', 100: '100%' }} />
        <div style={{ marginTop: 8 }}>
          <InputNumber min={0} max={100} value={grayRatio} onChange={(v) => setGrayRatio(v ?? 0)} suffix="%" />
        </div>
        <Checkbox style={{ marginTop: 12 }} checked={grayDualRun} onChange={(e) => setGrayDualRun(e.target.checked)}>
          双跑模式（新索引只写影子结果并记录对比指标）
        </Checkbox>
      </Modal>
    </div>
  );
}
