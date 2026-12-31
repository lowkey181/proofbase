import { useEffect, useMemo, useState } from 'react';
import {
  Alert,
  App,
  Button,
  Card,
  Col,
  Descriptions,
  Drawer,
  Row,
  Select,
  Space,
  Steps,
  Table,
  Tag,
  Typography,
} from 'antd';
import {
  CaretRightOutlined,
  CopyOutlined,
  DeleteOutlined,
  ReloadOutlined,
  RocketOutlined,
  StopOutlined,
} from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { ApiError } from '@/api/client';
import { BUILD_STAGES, BUILD_STATUS_LABELS, SNAPSHOT_STATUS_LABELS, STAGE_LABELS, errorMessage, stageLabel } from '@/api/dictionaries';
import { buildsApi } from '@/api/endpoints/builds';
import { evalApi } from '@/api/endpoints/eval';
import { kbApi } from '@/api/endpoints/kb';
import { opsApi } from '@/api/endpoints/ops';
import { snapshotsApi } from '@/api/endpoints/snapshots';
import { CopyableText } from '@/components/common/CopyableText';
import { DataTable } from '@/components/common/DataTable';
import { EmptyState } from '@/components/common/EmptyState';
import { ErrorState } from '@/components/common/ErrorState';
import { JsonBlock } from '@/components/common/JsonBlock';
import { PageHeader } from '@/components/common/PageHeader';
import { StatusTag } from '@/components/common/StatusTag';
import { pollInterval, usePermission } from '@/hooks/usePermission';
import { useAppStore } from '@/stores/app';
import { copyText, downloadText } from '@/utils/download';
import { formatDateTime, formatRate, truncateText } from '@/utils/format';
import { queryKeys } from '@/utils/queryKeys';
import type { BuildTask, EvalRate, SnapshotRecord } from '@/api/types';

interface EvalStageInfo {
  passed?: boolean;
  reason?: string | null;
  metrics?: {
    evalRunId?: string;
    retrieval?: { recallAtK?: EvalRate; hitRateAtK?: EvalRate };
    generation?: { faithfulness?: EvalRate; citationAccuracy?: EvalRate };
    gate?: { passed?: boolean; skipped?: boolean; skipReason?: string; reasons?: string[]; thresholds?: Record<string, number> };
  };
}

function evalInfoOf(checkpoint: Record<string, unknown> | null | undefined): EvalStageInfo | null {
  const stageData = checkpoint?.stageData as Record<string, unknown> | undefined;
  const evalData = stageData?.eval as EvalStageInfo | undefined;
  return evalData ?? null;
}

function stageSummary(stage: string, data: Record<string, unknown> | undefined): string {
  if (!data) return '';
  switch (stage) {
    case 'PARSE':
      return `解析 ${data.documents ?? '—'} 篇，重解析 ${data.reparsed ?? 0} 篇，跳过 ${data.skipped ?? 0} 篇`;
    case 'CHUNK':
      return `生成 ${data.chunks ?? '—'} 个切片，重新切分 ${data.rechunkedDocuments ?? 0} 篇，复用 ${data.reusedDocuments ?? 0} 篇${
        Array.isArray(data.degradedDocuments) && data.degradedDocuments.length > 0 ? `，降级合并 ${data.degradedDocuments.length} 篇` : ''
      }`;
    case 'EMBED':
      return `向量化 ${data.embedded ?? '—'} 个切片（${data.batches ?? 0} 批，版本 ${String(data.version ?? '—')}）`;
    case 'INDEX':
      return `写入快照 ${String(data.snapshotId ?? '—')}，文档 ${data.documents ?? '—'} 篇`;
    case 'GRAPH':
      return `实体 ${data.entities ?? 0} 个，关系 ${data.relations ?? 0} 条，待复核 ${data.pendingRelations ?? 0} 条，复核任务 ${data.reviewTasks ?? 0} 个`;
    case 'EVAL': {
      const passed = data.passed === true;
      return `评测闸门${passed ? '通过' : '未通过'}${data.reason ? `：${String(data.reason)}` : ''}`;
    }
    default:
      return '';
  }
}

function gatePassedOf(snapshot: SnapshotRecord | null | undefined): boolean | undefined {
  const gate = snapshot?.evalGate;
  if (!gate) return undefined;
  if (typeof gate.passed === 'boolean') return gate.passed;
  return undefined;
}

/** Build & snapshot page (F-BLD-01..06) backed by GET /api/builds, POST /api/builds/{id}/cancel and snapshot APIs. */
export default function BuildsPage() {
  const { kbId = '' } = useParams();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { message, modal } = App.useApp();
  const [searchParams, setSearchParams] = useSearchParams();
  const canWrite = usePermission('build:write');
  const recentBuilds = useAppStore((s) => s.recentBuilds);
  const addRecentBuild = useAppStore((s) => s.addRecentBuild);
  const updateRecentBuildSnapshot = useAppStore((s) => s.updateRecentBuildSnapshot);
  const [mode, setMode] = useState<'INCREMENTAL' | 'FULL'>('INCREMENTAL');
  const [detailSnapshot, setDetailSnapshot] = useState<SnapshotRecord | null>(null);
  const [snapshotStatusFilter, setSnapshotStatusFilter] = useState('ALL');
  const [buildStatusFilter, setBuildStatusFilter] = useState('ALL');
  const [buildPage, setBuildPage] = useState(0);
  const [buildSize, setBuildSize] = useState(10);
  const [snapshotPage, setSnapshotPage] = useState(0);
  const [snapshotSize, setSnapshotSize] = useState(10);

  const taskParam = searchParams.get('task');
  const kbRecent = useMemo(() => recentBuilds.filter((b) => b.kbId === kbId), [recentBuilds, kbId]);

  const { data: kb } = useQuery({ queryKey: queryKeys.kb(kbId), queryFn: () => kbApi.get(kbId), enabled: Boolean(kbId) });
  const { data: docPage } = useQuery({
    queryKey: queryKeys.documents(kbId, { scope: 'all' }, { page: 0, size: 1 }),
    queryFn: () => kbApi.documents(kbId, { page: 0, size: 1 }),
    enabled: Boolean(kbId),
  });

  // 服务端构建任务列表（GET /api/builds?kbId&status&page&size）
  const buildsQuery = useQuery({
    queryKey: queryKeys.buildsList(kbId, { status: buildStatusFilter === 'ALL' ? '' : buildStatusFilter }, { page: buildPage, size: buildSize }),
    queryFn: () =>
      buildsApi.list({
        kbId,
        status: buildStatusFilter === 'ALL' ? undefined : buildStatusFilter,
        page: buildPage,
        size: buildSize,
      }),
    enabled: Boolean(kbId),
    refetchInterval: (query) => {
      const items = query.state.data?.items ?? [];
      return pollInterval(items.some((t) => t.status === 'RUNNING' || t.status === 'PENDING'), 3000);
    },
  });

  const activeTaskId = taskParam || buildsQuery.data?.items[0]?.id || kbRecent[0]?.taskId || null;

  const taskQuery = useQuery({
    queryKey: queryKeys.build(activeTaskId || 'none'),
    queryFn: () => buildsApi.get(activeTaskId as string),
    enabled: Boolean(activeTaskId),
    refetchInterval: (query) => {
      const status = query.state.data?.status;
      return pollInterval(status !== 'SUCCEEDED' && status !== 'FAILED' && status !== 'CANCELLED', 2000);
    },
  });
  const task = taskQuery.data;

  useEffect(() => {
    if (task?.snapshotId) updateRecentBuildSnapshot(task.id, task.snapshotId);
  }, [task?.id, task?.snapshotId, updateRecentBuildSnapshot]);

  // 实际快照列表（GET /api/kbs/{kbId}/snapshots）
  const snapshotsQuery = useQuery({
    queryKey: queryKeys.snapshots(kbId, { page: snapshotPage, size: snapshotSize }),
    queryFn: () => snapshotsApi.list(kbId, { page: snapshotPage, size: snapshotSize }),
    enabled: Boolean(kbId),
    refetchInterval: (query) => {
      const items = query.state.data?.items ?? [];
      return pollInterval(items.some((s) => s.status === 'BUILDING'), 5000);
    },
  });

  const detailEvalQuery = useQuery({
    queryKey: queryKeys.snapshotEval(detailSnapshot?.id || 'none'),
    queryFn: () => snapshotsApi.evalResult(detailSnapshot!.id),
    enabled: detailSnapshot !== null,
    staleTime: 5_000,
  });

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['builds', kbId] });
    void queryClient.invalidateQueries({ queryKey: ['snapshots', kbId] });
    void queryClient.invalidateQueries({ queryKey: ['snapshot-eval'] });
    void queryClient.invalidateQueries({ queryKey: ['index-health'] });
  };

  const startMutation = useMutation({
    mutationFn: () => buildsApi.start(kbId, mode),
    onSuccess: (res) => {
      void message.success('构建任务已提交');
      addRecentBuild({ taskId: res.buildTaskId, kbId, snapshotId: res.snapshotId, createdAt: new Date().toISOString() });
      setSearchParams({ task: res.buildTaskId });
      invalidate();
    },
    onError: (err: Error & { code?: string }) => {
      if (err.code === 'BUILD_LOCKED') void message.warning('该知识空间已有构建进行中，请等待其结束或取消');
      else void message.error(err.message || '发起构建失败');
    },
  });

  const cancelMutation = useMutation({
    mutationFn: (taskId: string) => buildsApi.cancel(taskId),
    onSuccess: (res) => {
      void message.success(`构建任务已取消（状态：${BUILD_STATUS_LABELS[res.status] || res.status}）`);
      invalidate();
      void taskQuery.refetch();
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message || '取消构建失败'),
  });

  const rerunMutation = useMutation({
    mutationFn: (stage: string) => buildsApi.rerunStage(activeTaskId as string, stage),
    onSuccess: (res) => {
      void message.success('已提交阶段重跑');
      addRecentBuild({ taskId: res.buildTaskId, kbId, snapshotId: task?.snapshotId ?? null, createdAt: new Date().toISOString() });
      setSearchParams({ task: res.buildTaskId });
      invalidate();
    },
    onError: (err: Error) => void message.error(err.message || '阶段重跑失败'),
  });

  const resumeMutation = useMutation({
    mutationFn: () => buildsApi.resume(activeTaskId as string),
    onSuccess: () => {
      void message.success('已从断点续跑');
      invalidate();
      void taskQuery.refetch();
    },
    onError: (err: Error) => void message.error(err.message || '续跑失败'),
  });

  const purgeMutation = useMutation({
    mutationFn: (snapshotId: string) => snapshotsApi.purge(snapshotId),
    onSuccess: (res, snapshotId) => {
      if (res.alreadyPurged) void message.info('该快照已清理过');
      else if (res.purged) void message.success('快照清理完成，向量表 / 倒排索引 / 图谱关系已移除');
      else void message.warning('快照清理任务已入队但尚未投递成功，请稍后在死信中查看或重试');
      invalidate();
      void detailEvalQuery.refetch();
      setDetailSnapshot((prev) => (prev && prev.id === snapshotId ? { ...prev, purged: true } : prev));
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message || '快照清理失败'),
  });

  const rebuildStoreMutation = useMutation({
    mutationFn: (payload: { snapshotId: string; store: string }) =>
      opsApi.rebuildIndex({ kbId, snapshotId: payload.snapshotId, store: payload.store }),
    onSuccess: (res, payload) => {
      const rebuilt = res.rebuilt === false ? '（已入队待投递）' : '';
      void message.success(`已触发 ${payload.store} 定向重建${rebuilt}`);
      invalidate();
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message || '定向重建失败'),
  });

  const running = task && (task.status === 'RUNNING' || task.status === 'PENDING');

  const filteredSnapshots = useMemo(() => {
    const items = snapshotsQuery.data?.items ?? [];
    if (snapshotStatusFilter === 'ALL') return items;
    if (snapshotStatusFilter === 'PURGED') return items.filter((s) => s.purged);
    return items.filter((s) => s.status === snapshotStatusFilter);
  }, [snapshotsQuery.data, snapshotStatusFilter]);

  const copyFailure = async () => {
    if (!task) return;
    const text = `构建任务 ${task.id} 在阶段 ${task.stage} 失败\n错误码：${task.errorCode || '—'}\n错误信息：${task.errorMessage || '—'}\n知识空间：${task.kbId}\n快照：${task.snapshotId || '—'}`;
    if (await copyText(text)) void message.success('错误信息已复制');
  };

  const downloadReport = async (runId: string) => {
    try {
      const report = await evalApi.getReport(runId);
      downloadText(`eval-report-${runId}.md`, report.markdown || JSON.stringify(report, null, 2), 'text/markdown;charset=utf-8');
      void message.success('评测报告已下载');
    } catch (err) {
      void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : '下载评测报告失败');
    }
  };

  const stageIndex = (stage: string) => BUILD_STAGES.indexOf(stage as (typeof BUILD_STAGES)[number]);
  const completed = (task?.checkpoint?.completed ?? []) as string[];
  const failedStage = (task?.checkpoint?.lastFailedStage as string | undefined) || (task?.status === 'FAILED' ? task.stage : undefined);
  const currentStep = task ? (task.status === 'SUCCEEDED' ? BUILD_STAGES.length : Math.max(0, stageIndex(task.stage))) : 0;
  const stageData = ((task?.checkpoint?.stageData ?? {}) as Record<string, Record<string, unknown>>);

  const confirmCancel = (target: BuildTask) => {
    modal.confirm({
      title: '确认取消该构建任务？',
      content: `任务 ${target.id} 将在当前阶段边界停止，任务状态置为 CANCELLED，关联快照置为 FAILED 并释放构建锁。`,
      okText: '取消构建',
      okButtonProps: { danger: true },
      cancelText: '继续构建',
      onOk: async () => {
        await cancelMutation.mutateAsync(target.id);
      },
    });
  };

  const confirmPurge = (snapshot: SnapshotRecord) => {
    modal.confirm({
      title: `确认清理快照 ${truncateText(snapshot.id, 16)}？`,
      content: '清理会删除该快照对应的向量表、倒排索引、图谱关系与 artifact 记录；生效中、灰度中或构建中的快照受保护不可清理。此操作不可恢复。',
      okText: '确认清理',
      okButtonProps: { danger: true },
      onOk: async () => {
        await purgeMutation.mutateAsync(snapshot.id);
      },
    });
  };

  const evalDrawer = detailEvalQuery.data;
  const drawerGate = (() => {
    if (!detailSnapshot) return null;
    const gate = (evalDrawer?.eval as Record<string, unknown> | null | undefined)?.gate ?? detailSnapshot.evalGate;
    return gate && typeof gate === 'object' ? (gate as Record<string, unknown>) : null;
  })();
  const drawerMetrics = (evalDrawer?.eval ?? (detailSnapshot?.metrics?.eval as Record<string, unknown> | undefined) ?? null) as EvalStageInfo['metrics'] | null;
  const drawerEvalRunId =
    drawerMetrics?.evalRunId || (evalDrawer?.latestRun ? String((evalDrawer.latestRun as Record<string, unknown>).id ?? '') : '') || null;
  const latestRunStatus = evalDrawer?.latestRun ? String((evalDrawer.latestRun as Record<string, unknown>).status ?? '') : null;

  return (
    <div>
      <PageHeader
        title={`构建与快照${kb ? ` · ${kb.name}` : ''}`}
        description="发起构建并按 2 秒轮询六阶段进度；支持取消、失败续跑与单阶段重跑；快照列表与评测结果来自后端快照接口。"
        breadcrumb={[{ title: '知识空间', to: '/kbs' }, { title: kb?.name || kbId, to: `/kbs/${kbId}/documents` }, { title: '构建与快照' }]}
        extra={
          canWrite ? (
            <>
              <Select
                style={{ width: 170 }}
                value={mode}
                options={[
                  { value: 'INCREMENTAL', label: '增量构建（INCREMENTAL）' },
                  { value: 'FULL', label: '全量构建（FULL）' },
                ]}
                onChange={setMode}
                aria-label="构建模式"
              />
              <Button
                type="primary"
                icon={<CaretRightOutlined />}
                loading={startMutation.isPending}
                disabled={Boolean(running)}
                onClick={() =>
                  modal.confirm({
                    title: '确认发起构建？',
                    content: (
                      <div>
                        <p>
                          构建范围：知识空间内全部文档（{docPage?.total ?? '—'} 篇）；模式：{mode}。后端构建接口仅接受 kbId 与 mode，不支持只选部分文档。
                        </p>
                        <p>构建依次执行 PARSE → CHUNK → EMBED → INDEX → GRAPH → EVAL 六个阶段；同一知识空间同时只允许一个构建（互斥）。</p>
                      </div>
                    ),
                    okText: '发起构建',
                    onOk: async () => {
                      await startMutation.mutateAsync();
                    },
                  })
                }
                data-testid="start-build-button"
              >
                发起构建
              </Button>
            </>
          ) : null
        }
      />

      {activeTaskId && taskQuery.isLoading ? (
        <Card size="small" loading />
      ) : taskQuery.error ? (
        <ErrorState error={taskQuery.error} onRetry={() => void taskQuery.refetch()} />
      ) : task ? (
        <Card
          size="small"
          title={
            <Space wrap>
              <span>构建任务</span>
              <Typography.Text className="mono">{task.id}</Typography.Text>
              <StatusTag status={task.status} labels={BUILD_STATUS_LABELS} />
              <Tag>{task.mode}</Tag>
              {task.snapshotId ? <Tag color="blue">快照 {task.snapshotId.slice(0, 8)}…</Tag> : null}
            </Space>
          }
          extra={
            <Space>
              {running && canWrite ? (
                <Button size="small" danger icon={<StopOutlined />} loading={cancelMutation.isPending} onClick={() => confirmCancel(task)}>
                  取消构建
                </Button>
              ) : null}
              {task.status === 'FAILED' && canWrite ? (
                <Button size="small" icon={<ReloadOutlined />} loading={resumeMutation.isPending} onClick={() => resumeMutation.mutate()}>
                  从断点续跑
                </Button>
              ) : null}
              <Button size="small" onClick={() => void taskQuery.refetch()}>
                刷新
              </Button>
            </Space>
          }
        >
          <Steps
            size="small"
            current={currentStep}
            status={task.status === 'FAILED' ? 'error' : task.status === 'SUCCEEDED' ? 'finish' : task.status === 'CANCELLED' ? 'error' : 'process'}
            items={BUILD_STAGES.map((stage) => {
              const done = completed.includes(stage);
              const failed = task.status === 'FAILED' && failedStage === stage;
              const isCurrent = task.status === 'RUNNING' && task.stage === stage;
              return {
                title: `${STAGE_LABELS[stage]}（${stage}）`,
                status: failed ? 'error' : done ? 'finish' : isCurrent ? 'process' : 'wait',
                description: (
                  <Space direction="vertical" size={2}>
                    <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                      {stageSummary(stage, stageData[stage]) || (failed ? '失败' : done ? '已完成' : isCurrent ? '进行中…' : '等待中')}
                    </Typography.Text>
                    {canWrite && (done || failed) && task.status !== 'RUNNING' && task.status !== 'PENDING' ? (
                      <Button
                        type="link"
                        size="small"
                        style={{ padding: 0, height: 'auto' }}
                        onClick={() =>
                          modal.confirm({
                            title: `确认重跑阶段 ${STAGE_LABELS[stage]}（${stage}）？`,
                            content: '重跑该阶段将重新执行此阶段的全部处理（包括重新消耗 Embedding 与模型调用），已完成的前序阶段不受影响。',
                            okText: '重跑该阶段',
                            onOk: async () => {
                              await rerunMutation.mutateAsync(stage);
                            },
                          })
                        }
                      >
                        重跑该阶段
                      </Button>
                    ) : null}
                  </Space>
                ),
              };
            })}
          />

          {task.status === 'CANCELLED' ? (
            <Alert
              type="warning"
              showIcon
              style={{ marginTop: 16 }}
              message="构建任务已取消"
              description="任务在当前阶段边界停止，关联快照标记为 FAILED；可重新发起构建或对已完成阶段进行重跑。"
            />
          ) : null}

          {task.status === 'FAILED' ? (
            <Alert
              type="error"
              showIcon
              style={{ marginTop: 16 }}
              message={`构建在阶段 ${stageLabel(task.stage)}（${task.stage}）失败 · ${task.errorCode || 'UNKNOWN'}`}
              description={
                <Space direction="vertical" size={4}>
                  <span>错误信息：{task.errorMessage || '—'}</span>
                  <span>失败阶段：{failedStage || task.stage}；可重试：是（从断点续跑不重复消耗已完成阶段的 Embedding 调用）</span>
                  <Space>
                    <Button size="small" icon={<CopyOutlined />} onClick={() => void copyFailure()}>
                      复制错误信息
                    </Button>
                    <Button size="small" type="primary" loading={resumeMutation.isPending} onClick={() => resumeMutation.mutate()}>
                      从断点续跑
                    </Button>
                  </Space>
                </Space>
              }
            />
          ) : null}

          {task.status === 'SUCCEEDED' && task.snapshotId ? (
            <Alert
              type={evalInfoOf(task.checkpoint)?.passed === false ? 'warning' : 'success'}
              showIcon
              style={{ marginTop: 16 }}
              message={
                evalInfoOf(task.checkpoint)?.passed === false
                  ? '构建完成，但评测闸门未通过，快照被标记为 REJECTED，不可发布'
                  : '构建完成，快照已通过评测闸门（VALIDATED）'
              }
              description={
                <Space wrap>
                  <span>快照：{task.snapshotId}</span>
                  {evalInfoOf(task.checkpoint)?.metrics?.evalRunId ? (
                    <Button size="small" onClick={() => void downloadReport(evalInfoOf(task.checkpoint)!.metrics!.evalRunId as string)}>
                      下载评测报告
                    </Button>
                  ) : null}
                  <Button size="small" type="link" onClick={() => navigate(`/kbs/${kbId}/deployments`)}>
                    前往发布管理
                  </Button>
                </Space>
              }
            />
          ) : null}

          <Row gutter={12} style={{ marginTop: 16 }}>
            <Col span={14}>
              <Typography.Title level={5}>断点（checkpoint）</Typography.Title>
              <Descriptions size="small" column={2} bordered>
                <Descriptions.Item label="已完成阶段">{completed.length > 0 ? completed.join(' → ') : '—'}</Descriptions.Item>
                <Descriptions.Item label="最后完成阶段">{String(task.checkpoint?.lastCompletedStage ?? '—')}</Descriptions.Item>
                <Descriptions.Item label="最后失败阶段">{String(task.checkpoint?.lastFailedStage ?? '—')}</Descriptions.Item>
                <Descriptions.Item label="更新时间">{formatDateTime(task.updatedAt)}</Descriptions.Item>
              </Descriptions>
              <div style={{ marginTop: 8 }}>
                <JsonBlock value={task.checkpoint ?? {}} maxHeight={220} />
              </div>
            </Col>
            <Col span={10}>
              <Typography.Title level={5}>任务信息</Typography.Title>
              <Descriptions size="small" column={1} bordered>
                <Descriptions.Item label="任务 ID">
                  <CopyableText text={task.id} label="任务 ID" />
                </Descriptions.Item>
                <Descriptions.Item label="快照 ID">{task.snapshotId ? <CopyableText text={task.snapshotId} label="快照 ID" /> : '—'}</Descriptions.Item>
                <Descriptions.Item label="创建人">{task.createdBy || '—'}</Descriptions.Item>
                <Descriptions.Item label="创建时间">{formatDateTime(task.createdAt)}</Descriptions.Item>
                <Descriptions.Item label="更新时间">{formatDateTime(task.updatedAt)}</Descriptions.Item>
              </Descriptions>
            </Col>
          </Row>
        </Card>
      ) : (
        <Card size="small">
          <EmptyState
            title="还没有构建任务"
            description="上传文档后发起构建，系统会依次执行解析、切分、向量化、索引、图谱抽取与评测闸门。"
            action={
              canWrite ? (
                <Button type="primary" icon={<CaretRightOutlined />} loading={startMutation.isPending} onClick={() => startMutation.mutate()}>
                  发起构建
                </Button>
              ) : undefined
            }
          />
        </Card>
      )}

      <Card
        size="small"
        title={`构建任务列表（${buildsQuery.data?.total ?? 0}）`}
        className="section-gap"
        extra={
          <Space>
            <Select
              style={{ width: 150 }}
              value={buildStatusFilter}
              onChange={(v) => {
                setBuildStatusFilter(v);
                setBuildPage(0);
              }}
              options={[
                { value: 'ALL', label: '全部状态' },
                ...Object.entries(BUILD_STATUS_LABELS).map(([value, label]) => ({ value, label })),
              ]}
              aria-label="按构建状态筛选"
            />
            <Button size="small" icon={<ReloadOutlined />} onClick={() => void buildsQuery.refetch()}>
              刷新
            </Button>
          </Space>
        }
      >
        {buildsQuery.error ? (
          <ErrorState error={buildsQuery.error} onRetry={() => void buildsQuery.refetch()} compact />
        ) : (
          <DataTable<BuildTask>
            tableKey="builds"
            rowKey="id"
            loading={buildsQuery.isLoading}
            dataSource={buildsQuery.data?.items ?? []}
            scroll={{ x: 1150 }}
            onRow={(record) => ({ onClick: () => setSearchParams({ task: record.id }), style: { cursor: 'pointer' } })}
            emptyText={<EmptyState title="暂无构建任务" description="发起构建后任务会出现在这里，并自动刷新进度。" />}
            pagination={{
              current: buildPage + 1,
              pageSize: buildSize,
              total: buildsQuery.data?.total ?? 0,
              showSizeChanger: true,
              pageSizeOptions: [10, 20, 50],
              showTotal: (t) => `共 ${t} 个构建任务`,
              onChange: (p, s) => {
                setBuildPage(p - 1);
                setBuildSize(s);
              },
            }}
            columns={[
              {
                title: '任务 ID',
                dataIndex: 'id',
                width: 210,
                render: (v: string) => <span className="mono" style={{ fontSize: 11 }}>{truncateText(v, 20)}</span>,
              },
              { title: '状态', dataIndex: 'status', width: 110, render: (v: string) => <StatusTag status={v} labels={BUILD_STATUS_LABELS} /> },
              { title: '模式', dataIndex: 'mode', width: 110, render: (v: string) => <Tag>{v}</Tag> },
              { title: '当前阶段', dataIndex: 'stage', width: 110, render: (v: string) => stageLabel(v) },
              {
                title: '快照',
                dataIndex: 'snapshotId',
                width: 170,
                render: (v: string | null) => (v ? <span className="mono" style={{ fontSize: 11 }}>{truncateText(v, 16)}</span> : '—'),
              },
              { title: '创建人', dataIndex: 'createdBy', width: 90, render: (v: string | null) => v || '—' },
              { title: '发起时间', dataIndex: 'createdAt', width: 165, render: (v: string) => formatDateTime(v) },
              {
                title: '操作',
                key: 'actions',
                width: 130,
                fixed: 'right',
                render: (_, r) => (
                  <Space size={2}>
                    <Button
                      type="link"
                      size="small"
                      onClick={(e) => {
                        e.stopPropagation();
                        setSearchParams({ task: r.id });
                      }}
                    >
                      查看
                    </Button>
                    {canWrite && (r.status === 'RUNNING' || r.status === 'PENDING') ? (
                      <Button
                        type="link"
                        size="small"
                        danger
                        onClick={(e) => {
                          e.stopPropagation();
                          confirmCancel(r);
                        }}
                      >
                        取消
                      </Button>
                    ) : null}
                  </Space>
                ),
              },
            ]}
          />
        )}
      </Card>

      <Card
        size="small"
        title={`快照列表（${snapshotsQuery.data?.total ?? 0}）`}
        className="section-gap"
        extra={
          <Space>
            <Select
              style={{ width: 170 }}
              value={snapshotStatusFilter}
              onChange={(v) => {
                setSnapshotStatusFilter(v);
                setSnapshotPage(0);
              }}
              options={[
                { value: 'ALL', label: '全部状态' },
                { value: 'BUILDING', label: '构建中' },
                { value: 'VALIDATED', label: '已通过闸门' },
                { value: 'REJECTED', label: '未通过闸门' },
                { value: 'FAILED', label: '构建失败' },
                { value: 'PUBLISHED', label: '已发布' },
                { value: 'ROLLED_BACK', label: '已回滚' },
                { value: 'PURGED', label: '已清理' },
              ]}
              aria-label="按快照状态筛选"
            />
            <Button size="small" icon={<ReloadOutlined />} onClick={() => void snapshotsQuery.refetch()}>
              刷新
            </Button>
          </Space>
        }
      >
        {snapshotsQuery.error ? (
          <ErrorState error={snapshotsQuery.error} onRetry={() => void snapshotsQuery.refetch()} compact />
        ) : (
          <DataTable<SnapshotRecord>
            tableKey="snapshots"
            columns={[
              {
                title: '快照 ID',
                dataIndex: 'id',
                width: 230,
                render: (v: string, row) => (
                  <Space size={4} wrap>
                    <span className="mono">{truncateText(v, 16)}</span>
                    {row.active ? <Tag color="green">当前生效</Tag> : null}
                    {row.graying ? <Tag color="orange">灰度中</Tag> : null}
                    {row.purged ? <Tag>已清理</Tag> : null}
                  </Space>
                ),
              },
              {
                title: '状态',
                dataIndex: 'status',
                width: 140,
                render: (v: string, row) => (
                  <Space size={4}>
                    <StatusTag status={v} labels={SNAPSHOT_STATUS_LABELS} />
                    {row.purged ? <Tag>PURGED</Tag> : null}
                  </Space>
                ),
              },
              { title: '文档数', dataIndex: 'docCount', width: 80, render: (v: number | null) => v ?? '—' },
              { title: '切片数', dataIndex: 'chunkCount', width: 80, render: (v: number | null) => v ?? '—' },
              {
                title: '评测闸门',
                key: 'gate',
                width: 120,
                render: (_, row) => {
                  const gate = row.evalGate && typeof row.evalGate === 'object' ? (row.evalGate as Record<string, unknown>) : null;
                  if (gate?.skipped === true) {
                    return <Tag color="orange">跳过（未评测）</Tag>;
                  }
                  const passed = gatePassedOf(row);
                  if (passed === undefined) return <Tag>—</Tag>;
                  return <Tag color={passed ? 'green' : 'red'}>{passed ? '通过' : '未通过'}</Tag>;
                },
              },
              {
                title: '构建任务',
                dataIndex: 'buildTaskId',
                width: 170,
                render: (v: string | null) => (v ? <span className="mono" style={{ fontSize: 11 }}>{truncateText(v, 14)}</span> : '—'),
              },
              { title: '创建时间', dataIndex: 'createdAt', width: 165, render: (v: string) => formatDateTime(v) },
              {
                title: '操作',
                key: 'actions',
                width: 170,
                fixed: 'right',
                render: (_, row) => (
                  <Space size={2}>
                    <Button type="link" size="small" onClick={() => setDetailSnapshot(row)}>
                      详情
                    </Button>
                    <Button type="link" size="small" icon={<RocketOutlined />} disabled={row.purged} onClick={() => navigate(`/kbs/${kbId}/deployments?snapshot=${row.id}`)}>
                      去发布
                    </Button>
                  </Space>
                ),
              },
            ]}
            dataSource={filteredSnapshots}
            rowKey="id"
            loading={snapshotsQuery.isLoading}
            emptyText={<EmptyState title="暂无快照" description="发起一次构建后，快照会出现在这里（含构建中、通过/未通过闸门、已发布与已清理状态）。" />}
            pagination={{
              current: snapshotPage + 1,
              pageSize: snapshotSize,
              total: snapshotsQuery.data?.total ?? 0,
              showSizeChanger: true,
              pageSizeOptions: [10, 20, 50],
              showTotal: (t) => `共 ${t} 个快照`,
              onChange: (p, s) => {
                setSnapshotPage(p - 1);
                setSnapshotSize(s);
              },
            }}
          />
        )}
      </Card>

      <Drawer
        open={detailSnapshot !== null}
        onClose={() => setDetailSnapshot(null)}
        width={680}
        title={detailSnapshot ? `快照详情 ${truncateText(detailSnapshot.id, 18)}` : '快照详情'}
        extra={
          detailSnapshot && canWrite ? (
            <Button
              size="small"
              danger
              icon={<DeleteOutlined />}
              disabled={detailSnapshot.active || detailSnapshot.graying || detailSnapshot.purged || detailSnapshot.status === 'BUILDING'}
              loading={purgeMutation.isPending}
              onClick={() => confirmPurge(detailSnapshot)}
            >
              清理快照
            </Button>
          ) : null
        }
      >
        {detailSnapshot ? (
          <Space direction="vertical" size={12} style={{ width: '100%' }}>
            <Descriptions size="small" column={2} bordered>
              <Descriptions.Item label="快照 ID" span={2}>
                <CopyableText text={detailSnapshot.id} label="快照 ID" />
              </Descriptions.Item>
              <Descriptions.Item label="状态">
                <Space size={4}>
                  <StatusTag status={detailSnapshot.status} labels={SNAPSHOT_STATUS_LABELS} />
                  {detailSnapshot.purged ? <Tag>已清理</Tag> : null}
                </Space>
              </Descriptions.Item>
              <Descriptions.Item label="当前生效">{detailSnapshot.active ? '是' : '否'}</Descriptions.Item>
              <Descriptions.Item label="灰度中">{detailSnapshot.graying ? '是' : '否'}</Descriptions.Item>
              <Descriptions.Item label="文档数">{detailSnapshot.docCount ?? '—'}</Descriptions.Item>
              <Descriptions.Item label="切片数">{detailSnapshot.chunkCount ?? '—'}</Descriptions.Item>
              <Descriptions.Item label="构建任务" span={2}>
                {detailSnapshot.buildTaskId ? <CopyableText text={detailSnapshot.buildTaskId} label="构建任务" /> : '—'}
              </Descriptions.Item>
              <Descriptions.Item label="创建时间">{formatDateTime(detailSnapshot.createdAt)}</Descriptions.Item>
              <Descriptions.Item label="更新时间">{formatDateTime(detailSnapshot.updatedAt)}</Descriptions.Item>
            </Descriptions>

            <Typography.Title level={5}>评测结果（GET /api/snapshots/&#123;id&#125;/eval）</Typography.Title>
            {detailEvalQuery.isLoading ? (
              <Typography.Text>加载评测结果…</Typography.Text>
            ) : detailEvalQuery.error ? (
              <ErrorState error={detailEvalQuery.error} onRetry={() => void detailEvalQuery.refetch()} compact />
            ) : drawerGate || drawerMetrics ? (
              <>
                <Alert
                  type={drawerGate?.passed === true || (drawerGate?.passed === undefined && detailSnapshot.status === 'VALIDATED') ? 'success' : 'warning'}
                  showIcon
                  message={
                    drawerGate?.skipped
                      ? drawerGate?.skipReason === 'insufficient_applicable_questions'
                        ? '评测闸门已跳过（适用题不足，未评测）'
                        : '评测闸门已跳过（无适用评测题，未评测）'
                      : drawerGate?.passed === true
                        ? '评测闸门通过'
                        : drawerGate?.passed === false
                          ? '评测闸门未通过'
                          : `快照状态：${SNAPSHOT_STATUS_LABELS[detailSnapshot.status] || detailSnapshot.status}`
                  }
                  description={
                    <Space direction="vertical" size={2}>
                      {Array.isArray(drawerGate?.reasons) && (drawerGate?.reasons as string[]).length > 0 ? (
                        <span>原因：{(drawerGate?.reasons as string[]).join('；')}</span>
                      ) : null}
                      {latestRunStatus ? <span>最近评测运行：{latestRunStatus}</span> : null}
                    </Space>
                  }
                />
                <Table
                  size="small"
                  pagination={false}
                  rowKey="name"
                  dataSource={[
                    { name: 'Recall@K', rate: drawerMetrics?.retrieval?.recallAtK },
                    { name: 'HitRate@K', rate: drawerMetrics?.retrieval?.hitRateAtK },
                    { name: 'Faithfulness', rate: drawerMetrics?.generation?.faithfulness },
                    { name: '引用准确率', rate: drawerMetrics?.generation?.citationAccuracy },
                  ]}
                  columns={[
                    { title: '指标', dataIndex: 'name' },
                    { title: '分子', render: (_, r) => r.rate?.numerator ?? '—' },
                    { title: '分母', render: (_, r) => r.rate?.denominator ?? '—' },
                    { title: '数值', render: (_, r) => (r.rate ? formatRate(r.rate.value) : '—') },
                  ]}
                />
                {drawerEvalRunId ? (
                  <Space wrap>
                    <Button icon={<CopyOutlined />} onClick={() => void downloadReport(drawerEvalRunId)}>
                      下载评测报告（Markdown）
                    </Button>
                    <Button type="link" onClick={() => navigate(`/kbs/${kbId}/evaluation?run=${drawerEvalRunId}`)}>
                      在评测中心查看
                    </Button>
                  </Space>
                ) : null}
              </>
            ) : (
              <Alert type="info" showIcon message="该快照暂无评测结果" description="构建 EVAL 阶段尚未生成评测结果，或该快照在评测闸门之前失败。" />
            )}

            <Typography.Title level={5}>索引与产物</Typography.Title>
            <Alert
              type="info"
              showIcon
              message="按存储定向重建（POST /api/index/rebuild）"
              description="可对当前快照分别重建向量索引（VECTOR）、倒排索引（LEXICAL）或图谱（GRAPH）；清理快照会移除三端索引与 artifact 记录。生效中、灰度中与构建中的快照受保护。"
            />
            <Space wrap>
              {(['VECTOR', 'LEXICAL', 'GRAPH'] as const).map((store) => (
                <Button
                  key={store}
                  size="small"
                  disabled={!canWrite || detailSnapshot.purged}
                  loading={rebuildStoreMutation.isPending && rebuildStoreMutation.variables?.store === store}
                  onClick={() => rebuildStoreMutation.mutate({ snapshotId: detailSnapshot.id, store })}
                >
                  重建 {store}
                </Button>
              ))}
              <Button size="small" type="link" onClick={() => navigate('/ops')}>
                查看索引健康
              </Button>
            </Space>

            <Typography.Title level={5}>原始指标 JSON</Typography.Title>
            <JsonBlock value={detailSnapshot.metrics ?? {}} maxHeight={220} />
          </Space>
        ) : null}
      </Drawer>
    </div>
  );
}
