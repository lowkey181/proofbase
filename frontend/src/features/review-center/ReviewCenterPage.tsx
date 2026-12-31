import { useEffect, useMemo, useState } from 'react';
import {
  Alert,
  App,
  Button,
  Card,
  Checkbox,
  Col,
  Descriptions,
  Input,
  InputNumber,
  Modal,
  Row,
  Select,
  Space,
  Statistic,
  Table,
  Tabs,
  Tag,
  Typography,
} from 'antd';
import { CheckOutlined, CloseOutlined, ReloadOutlined, StopOutlined, ToolOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError } from '@/api/client';
import {
  DEAD_LETTER_CATEGORY_LABELS,
  DIFF_TYPE_LABELS,
  EVENT_TYPE_LABELS,
  RELATION_TYPE_LABELS,
  REVIEW_DECISION_LABELS,
  REVIEW_TYPE_LABELS,
  STORE_TYPE_LABELS,
  errorMessage,
} from '@/api/dictionaries';
import { opsApi } from '@/api/endpoints/ops';
import { reviewApi } from '@/api/endpoints/review';
import { CopyableText } from '@/components/common/CopyableText';
import { DataTable } from '@/components/common/DataTable';
import { EmptyState } from '@/components/common/EmptyState';
import { ErrorState } from '@/components/common/ErrorState';
import { JsonBlock } from '@/components/common/JsonBlock';
import { PageHeader } from '@/components/common/PageHeader';
import { StatusTag } from '@/components/common/StatusTag';
import { usePermission } from '@/hooks/usePermission';
import { formatDateTime, truncateText } from '@/utils/format';
import { queryKeys } from '@/utils/queryKeys';
import type { DeadLetter, ReconcileDiff, ReviewTask } from '@/api/types';

// ---------- 死信 ----------

function resolutionLabel(resolution: string | null): string {
  if (!resolution) return '已处理';
  if (resolution.startsWith('DISMISSED:')) return '已忽略';
  if (resolution.startsWith('REDRIVEN:')) return '已重投';
  if (resolution.startsWith('SKIPPED')) return '已跳过';
  return resolution;
}

function DeadLettersTab() {
  const { message, modal } = App.useApp();
  const queryClient = useQueryClient();
  const canWrite = usePermission('ops:write');
  const [page, setPage] = useState(0);
  const [size, setSize] = useState(10);
  const [reasonFilter, setReasonFilter] = useState<string | undefined>();
  const [selected, setSelected] = useState<React.Key[]>([]);
  const [dismissTargets, setDismissTargets] = useState<DeadLetter[]>([]);
  const [dismissNote, setDismissNote] = useState('');

  const { data, isLoading, error, refetch } = useQuery({
    queryKey: queryKeys.deadLetters({ page, size }),
    queryFn: () => opsApi.listDeadLetters({ page, size }),
  });
  const { data: patrols, refetch: refetchPatrols } = useQuery({
    queryKey: queryKeys.deadLetterPatrols(),
    queryFn: () => opsApi.listPatrols(10),
  });
  const { data: stats, refetch: refetchStats } = useQuery({
    queryKey: queryKeys.deadLetterStats(),
    queryFn: () => opsApi.deadLetterStats(),
  });

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['dead-letters'] });
    void queryClient.invalidateQueries({ queryKey: ['dead-letter-patrols'] });
    void queryClient.invalidateQueries({ queryKey: ['dead-letter-stats'] });
    void queryClient.invalidateQueries({ queryKey: ['metrics'] });
    void queryClient.invalidateQueries({ queryKey: ['metrics-summary'] });
  };

  const redriveMutation = useMutation({
    mutationFn: async (ids: string[]) => {
      if (ids.length === 1) {
        const res = await opsApi.redriveDeadLetter(ids[0]);
        const delivered = res.delivered !== false;
        return { total: 1, delivered: delivered ? 1 : 0, results: [{ deadLetterId: ids[0], status: delivered ? 'SENT' : 'RETRYING_OR_DEAD_LETTERED_AGAIN', delivered }] };
      }
      return opsApi.redriveDeadLettersBatch(ids);
    },
    onSuccess: (result) => {
      const failed = result.results.filter((r) => r.error || r.status === 'ERROR');
      if (failed.length === 0 && result.delivered === result.total) {
        void message.success(`已处理 ${result.total} 条死信，成功投递 ${result.delivered} 条`);
      } else if (failed.length === 0) {
        void message.warning(`已处理 ${result.total} 条死信，成功投递 ${result.delivered} 条，其余仍在重试或已再次进入死信`);
      } else {
        void message.warning(`批量重投完成：共 ${result.total} 条，投递成功 ${result.delivered} 条，失败 ${failed.length} 条（${failed[0].error || failed[0].status}）`);
      }
      setSelected([]);
      invalidate();
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message || '重投失败'),
  });

  const dismissMutation = useMutation({
    mutationFn: async ({ ids, note }: { ids: string[]; note?: string }) => {
      if (ids.length === 1) {
        const res = await opsApi.dismissDeadLetter(ids[0], note);
        return {
          total: 1,
          dismissed: 1,
          results: [{ deadLetterId: ids[0], status: res.status || 'DISMISSED' }],
        };
      }
      return opsApi.dismissDeadLettersBatch(ids, note);
    },
    onSuccess: (result) => {
      const failed = result.results.filter((r) => r.error || r.status === 'ERROR');
      if (failed.length === 0) {
        void message.success(`已忽略 ${result.dismissed} 条死信`);
      } else {
        void message.warning(`批量忽略完成：共 ${result.total} 条，成功 ${result.dismissed} 条，失败 ${failed.length} 条（${failed[0].error || failed[0].status}）`);
      }
      setSelected([]);
      setDismissTargets([]);
      setDismissNote('');
      invalidate();
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message || '忽略失败'),
  });

  const patrolMutation = useMutation({
    mutationFn: () => opsApi.patrol(),
    onSuccess: (res) => {
      void message.success(
        `死信巡检已执行：未解决 ${res.unresolved_count ?? '—'} 条，自动重投成功 ${res.redriven_count ?? 0} 条`,
      );
      invalidate();
      void refetchPatrols();
      void refetchStats();
    },
    onError: (err: Error) => void message.error(err.message || '巡检失败'),
  });

  const rows = data?.items ?? [];
  const reasons = useMemo(() => Array.from(new Set(rows.map((r) => r.reason).filter((r): r is string => Boolean(r)))), [rows]);
  const filtered = reasonFilter ? rows.filter((r) => r.reason === reasonFilter) : rows;

  const confirmRedrive = (targets: DeadLetter[]) => {
    if (targets.length === 0) return;
    modal.confirm({
      title: `确认重投 ${targets.length} 条死信？`,
      content: `重投会重置重试计数并重新进入 outbox 投递流程；受影响事件类型：${Array.from(new Set(targets.map((t) => t.event_type || '—'))).join('、')}。`,
      okText: `确认重投 ${targets.length} 条`,
      onOk: async () => {
        await redriveMutation.mutateAsync(targets.map((t) => t.id));
      },
    });
  };

  return (
    <Space direction="vertical" size={12} style={{ width: '100%' }}>
      <Card
        size="small"
        title="死信统计（GET /api/dead-letters/stats）"
        extra={
          <Button size="small" icon={<ReloadOutlined />} onClick={() => void refetchStats()}>
            刷新统计
          </Button>
        }
      >
        {stats ? (
          <>
            <Space size={32} wrap style={{ marginBottom: 8 }}>
              <Statistic title="死信总数" value={stats.total} valueStyle={{ fontSize: 18 }} />
              <Statistic title="未解决" value={stats.unresolved} valueStyle={{ fontSize: 18, color: stats.unresolved > 0 ? '#ff4d4f' : undefined }} />
            </Space>
            <Row gutter={12}>
              <Col span={12}>
                <Typography.Text strong>按事件类型（未解决）</Typography.Text>
                <div style={{ marginTop: 6 }}>
                  {Object.keys(stats.byEventType).length === 0 ? (
                    <Typography.Text type="secondary">无</Typography.Text>
                  ) : (
                    <Space wrap>
                      {Object.entries(stats.byEventType).map(([type, count]) => (
                        <Tag key={type} color="blue">
                          {EVENT_TYPE_LABELS[type] || type}：{count}
                        </Tag>
                      ))}
                    </Space>
                  )}
                </div>
              </Col>
              <Col span={12}>
                <Typography.Text strong>按原因分类（未解决）</Typography.Text>
                <div style={{ marginTop: 6 }}>
                  {Object.keys(stats.byReasonCategory).length === 0 ? (
                    <Typography.Text type="secondary">无</Typography.Text>
                  ) : (
                    <Space wrap>
                      {Object.entries(stats.byReasonCategory).map(([cat, count]) => (
                        <Tag key={cat} color={cat === 'TIMEOUT' ? 'orange' : cat === 'DEPENDENCY_UNAVAILABLE' ? 'red' : 'default'}>
                          {DEAD_LETTER_CATEGORY_LABELS[cat] || cat}：{count}
                        </Tag>
                      ))}
                    </Space>
                  )}
                </div>
              </Col>
            </Row>
          </>
        ) : (
          <Typography.Text type="secondary">加载死信统计…</Typography.Text>
        )}
      </Card>

      <Card
        size="small"
        title="死信列表（F-REV-01）"
        extra={
          <Space>
            <Select
              allowClear
              style={{ width: 260 }}
              placeholder="按原因筛选（当前页）"
              value={reasonFilter}
              options={reasons.map((r) => ({ value: r, label: truncateText(r, 34) }))}
              onChange={setReasonFilter}
            />
            {canWrite ? (
              <>
                <Button icon={<ToolOutlined />} loading={patrolMutation.isPending} onClick={() => patrolMutation.mutate()}>
                  执行死信巡检
                </Button>
                <Button danger disabled={selected.length === 0} loading={redriveMutation.isPending} onClick={() => confirmRedrive(rows.filter((r) => selected.includes(r.id)))}>
                  批量重投（{selected.length}）
                </Button>
                <Button
                  disabled={selected.length === 0}
                  loading={dismissMutation.isPending}
                  onClick={() => {
                    setDismissTargets(rows.filter((r) => selected.includes(r.id)));
                    setDismissNote('');
                  }}
                >
                  批量忽略（{selected.length}）
                </Button>
              </>
            ) : (
              <Tag>只读角色</Tag>
            )}
          </Space>
        }
      >
        {error ? (
          <ErrorState error={error} onRetry={() => void refetch()} />
        ) : (
          <DataTable<DeadLetter>
            tableKey="dead-letters"
            rowKey="id"
            loading={isLoading}
            dataSource={filtered}
            scroll={{ x: 1300 }}
            rowSelection={{ selectedRowKeys: selected, onChange: setSelected, getCheckboxProps: (r) => ({ disabled: Boolean(r.resolved_at) }) }}
            emptyText={<EmptyState title="没有死信" description="投递失败超过最大重试次数的事件会进入死信队列，可在此重投或忽略。" />}
            pagination={{
              current: page + 1,
              pageSize: size,
              total: data?.total ?? 0,
              showSizeChanger: true,
              onChange: (p, s) => { setPage(p - 1); setSize(s); },
              showTotal: (t) => `共 ${t} 条死信`,
            }}
            columns={[
              { title: '事件类型', dataIndex: 'event_type', width: 150, render: (v: string | null) => <Tag>{EVENT_TYPE_LABELS[v || ''] || v || '—'}</Tag> },
              { title: '聚合 ID', dataIndex: 'aggregate_id', width: 200, render: (v: string | null) => (v ? <span className="mono" style={{ fontSize: 11 }}>{truncateText(v, 20)}</span> : '—') },
              { title: '重试次数', dataIndex: 'retry_count', width: 90, render: (v: number | null) => v ?? '—' },
              { title: '失败原因', dataIndex: 'reason', width: 260, render: (v: string | null) => (v ? <Typography.Text ellipsis={{ tooltip: v }} style={{ maxWidth: 240 }}>{v}</Typography.Text> : '—') },
              { title: '入死信时间', dataIndex: 'created_at', width: 170, render: (v: string) => formatDateTime(v) },
              {
                title: '状态',
                key: 'status',
                width: 130,
                render: (_, r) => (r.resolved_at ? <StatusTag status="RESOLVED" labels={{ RESOLVED: '已处理' }} tooltip={r.resolution || undefined} /> : <StatusTag status="OPEN" labels={{ OPEN: '待处理' }} />),
              },
              {
                title: '操作',
                key: 'actions',
                width: 150,
                fixed: 'right',
                render: (_, r) =>
                  r.resolved_at ? (
                    <Typography.Text type="secondary" style={{ fontSize: 12 }}>{resolutionLabel(r.resolution)}</Typography.Text>
                  ) : canWrite ? (
                    <Space size={0}>
                      <Button size="small" type="link" icon={<ReloadOutlined />} onClick={() => confirmRedrive([r])}>
                        重投
                      </Button>
                      <Button
                        size="small"
                        type="link"
                        icon={<StopOutlined />}
                        onClick={() => {
                          setDismissTargets([r]);
                          setDismissNote('');
                        }}
                      >
                        忽略
                      </Button>
                    </Space>
                  ) : (
                    <Typography.Text type="secondary" style={{ fontSize: 12 }}>只读</Typography.Text>
                  ),
              },
            ]}
          />
        )}
      </Card>

      <Modal
        title={`忽略 ${dismissTargets.length} 条死信`}
        open={dismissTargets.length > 0}
        onCancel={() => {
          setDismissTargets([]);
          setDismissNote('');
        }}
        onOk={() => dismissMutation.mutate({ ids: dismissTargets.map((t) => t.id), note: dismissNote.trim() || undefined })}
        okText="确认忽略"
        confirmLoading={dismissMutation.isPending}
        destroyOnHidden
      >
        <Typography.Paragraph type="secondary">
          忽略只会关闭死信并停止巡检自动重投，不会删除 outbox 事件或再次投递该事件；适用于旧快照维度不兼容等无需再重试的事件。
        </Typography.Paragraph>
        <Input.TextArea
          rows={3}
          maxLength={200}
          showCount
          placeholder="处理说明（可选）"
          value={dismissNote}
          onChange={(e) => setDismissNote(e.target.value)}
        />
      </Modal>

      <Card size="small" title="巡检记录（最近 10 次）">
        <Table
          size="small"
          rowKey="id"
          loading={!patrols}
          dataSource={patrols ?? []}
          pagination={false}
          columns={[
            { title: '巡检时间', dataIndex: 'run_at', width: 180, render: (v: string) => formatDateTime(v) },
            { title: '未解决死信数', dataIndex: 'unresolved_count', width: 130 },
            { title: '重投数', dataIndex: 'redriven_count', width: 100 },
            { title: '备注', dataIndex: 'note' },
          ]}
        />
      </Card>
    </Space>
  );
}

// ---------- 审核任务 ----------

function TaskResolveModal({ task, onClose }: { task: ReviewTask | null; onClose: () => void }) {
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [comment, setComment] = useState('');
  const [relationType, setRelationType] = useState<string | undefined>();
  const [reverseDirection, setReverseDirection] = useState(false);
  const [confidence, setConfidence] = useState<number | null>(null);
  const canWrite = usePermission('ops:write');
  const payload = (task?.payload || {}) as Record<string, unknown>;

  // 切换到其他任务时清空修正字段。
  useEffect(() => {
    if (!task) return;
    setComment('');
    setRelationType(task.type === 'GRAPH_RELATION' && typeof task.payload?.type === 'string' ? (task.payload.type as string) : undefined);
    setReverseDirection(false);
    setConfidence(
      task.type === 'GRAPH_RELATION' && typeof task.payload?.confidence === 'number' ? (task.payload.confidence as number) : null,
    );
  }, [task]);

  const resolveMutation = useMutation({
    mutationFn: (payloadIn: { decision: 'APPROVE' | 'REJECT'; comment?: string; relationType?: string; reverseDirection?: boolean; confidence?: number }) =>
      reviewApi.resolveTask(task!.id, payloadIn),
    onSuccess: (_, payloadIn) => {
      if (payloadIn.decision === 'APPROVE') {
        if (task?.type === 'PARSE_FAIL') {
          const kind = String(task.payload?.kind ?? 'PARSE_FAIL');
          void message.success(
            kind === 'CHUNK_VALIDATION' ? '已通过复核并将版本重置为 PARSED，可重新发起构建' : '已通过复核并重新解析文档版本',
          );
        } else {
          void message.success('已通过并回写系统');
        }
      } else {
        void message.success('已拒绝并回写系统');
      }
      void queryClient.invalidateQueries({ queryKey: ['review-tasks'] });
      void queryClient.invalidateQueries({ queryKey: ['graph-entities'] });
      void queryClient.invalidateQueries({ queryKey: ['graph-neighbors'] });
      void queryClient.invalidateQueries({ queryKey: ['graph-relations'] });
      void queryClient.invalidateQueries({ queryKey: ['documents'] });
      void queryClient.invalidateQueries({ queryKey: ['metrics'] });
      setComment('');
      onClose();
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message),
  });

  if (!task) return null;
  const isMerge = task.type === 'ENTITY_MERGE';
  const isRelation = task.type === 'GRAPH_RELATION';
  const isParseFail = task.type === 'PARSE_FAIL';
  const parseKind = String(payload.kind ?? 'PARSE_FAIL');
  const isChunkValidation = parseKind === 'CHUNK_VALIDATION';

  const approveRelation = () =>
    resolveMutation.mutate({
      decision: 'APPROVE',
      comment: comment || undefined,
      relationType,
      reverseDirection: reverseDirection || undefined,
      confidence: confidence === null || Number.isNaN(confidence) ? undefined : confidence,
    });

  return (
    <Modal
      open={task !== null}
      onCancel={onClose}
      title={`${REVIEW_TYPE_LABELS[task.type] || task.type} · ${task.id}`}
      width={760}
      footer={
        <Space>
          <Button onClick={onClose}>{canWrite ? '稍后处理' : '关闭'}</Button>
          {canWrite ? (
            <>
              <Button danger icon={<CloseOutlined />} loading={resolveMutation.isPending} onClick={() => resolveMutation.mutate({ decision: 'REJECT', comment: comment || undefined })}>
                {isParseFail ? '标记忽略' : '拒绝'}
              </Button>
              {isParseFail ? (
                <Button
                  type="primary"
                  loading={resolveMutation.isPending}
                  onClick={() => resolveMutation.mutate({ decision: 'APPROVE', comment: comment || (isChunkValidation ? '通过切分复核' : '重新解析') })}
                >
                  {isChunkValidation ? '通过并重置为已解析' : '重新解析'}
                </Button>
              ) : (
                <Button type="primary" icon={<CheckOutlined />} loading={resolveMutation.isPending} onClick={() => (isRelation ? approveRelation() : resolveMutation.mutate({ decision: 'APPROVE', comment: comment || undefined }))}>
                  {isMerge ? '合并' : '确认关系'}
                </Button>
              )}
            </>
          ) : null}
        </Space>
      }
      destroyOnHidden
    >
      <Space direction="vertical" size={12} style={{ width: '100%' }}>
        <Descriptions size="small" column={2} bordered>
          <Descriptions.Item label="类型">{REVIEW_TYPE_LABELS[task.type] || task.type}</Descriptions.Item>
          <Descriptions.Item label="状态"><StatusTag status={task.status} labels={{ PENDING: '待处理', RESOLVED: '已处理' }} /></Descriptions.Item>
          <Descriptions.Item label="目标类型">{task.targetType || '—'}</Descriptions.Item>
          <Descriptions.Item label="目标 ID">{task.targetId || '—'}</Descriptions.Item>
          <Descriptions.Item label="创建时间">{formatDateTime(task.createdAt)}</Descriptions.Item>
          <Descriptions.Item label="原因">{String(payload.reason ?? '—')}</Descriptions.Item>
        </Descriptions>

        {isMerge ? (
          <Row gutter={12}>
            <Col span={12}>
              <Card size="small" type="inner" title="候选实体 A（source）">
                <Descriptions size="small" column={1}>
                  <Descriptions.Item label="实体 ID">{String(payload.sourceEntityId ?? '—')}</Descriptions.Item>
                  <Descriptions.Item label="名称">{String(payload.sourceName ?? payload.alias ?? '—')}</Descriptions.Item>
                </Descriptions>
              </Card>
            </Col>
            <Col span={12}>
              <Card size="small" type="inner" title="候选实体 B（target）">
                <Descriptions size="small" column={1}>
                  <Descriptions.Item label="实体 ID">{String(payload.targetEntityId ?? '—')}</Descriptions.Item>
                  <Descriptions.Item label="名称">{String(payload.targetName ?? '—')}</Descriptions.Item>
                </Descriptions>
              </Card>
            </Col>
            <Col span={24}>
              <Typography.Text type="secondary">
                合并后 source 实体的别名与关系将归并到 target 实体（可追溯、可回滚：POST /api/graph/merges/&#123;id&#125;/rollback）。原文出处与别名冲突见 payload。
              </Typography.Text>
            </Col>
          </Row>
        ) : null}

        {isRelation ? (
          <Card size="small" type="inner" title="关系三元组与纠偏">
            <Space size={8} wrap style={{ marginBottom: 8 }}>
              <Tag color="blue">{String(payload.sourceName ?? '?')}</Tag>
              <Tag>{String(payload.type ?? '—')}</Tag>
              <Tag color="purple">{String(payload.targetName ?? '?')}</Tag>
              <Tag>置信度 {typeof payload.confidence === 'number' ? (payload.confidence as number).toFixed(2) : '—'}</Tag>
              <Tag color="orange">{String(payload.reason ?? '待审核')}</Tag>
            </Space>
            <Typography.Paragraph style={{ marginBottom: 8 }}>原文：{String(payload.sentence ?? '—')}</Typography.Paragraph>
            <Typography.Text type="secondary">
              来源 chunk：{payload.sourceChunkId ? <CopyableText text={String(payload.sourceChunkId)} label=" chunkId" /> : '—'}
            </Typography.Text>
            {task.status === 'PENDING' ? (
              <Row gutter={12} style={{ marginTop: 12 }}>
                <Col span={10}>
                  <Typography.Text strong>关系类型（relationType）</Typography.Text>
                  <Select
                    style={{ width: '100%', marginTop: 4 }}
                    value={relationType}
                    onChange={setRelationType}
                    options={Object.keys(RELATION_TYPE_LABELS).map((type) => ({ value: type, label: type }))}
                    placeholder="保持原类型"
                  />
                </Col>
                <Col span={7}>
                  <Typography.Text strong>置信度（0~1）</Typography.Text>
                  <InputNumber
                    style={{ width: '100%', marginTop: 4 }}
                    min={0}
                    max={1}
                    step={0.01}
                    value={confidence ?? undefined}
                    onChange={(v) => setConfidence(typeof v === 'number' ? v : null)}
                    placeholder="保持原置信度"
                  />
                </Col>
                <Col span={7}>
                  <Typography.Text strong>方向纠偏</Typography.Text>
                  <div style={{ marginTop: 8 }}>
                    <Checkbox checked={reverseDirection} onChange={(e) => setReverseDirection(e.target.checked)}>
                      反转方向（source ↔ target）
                    </Checkbox>
                  </div>
                </Col>
              </Row>
            ) : null}
          </Card>
        ) : null}

        {isParseFail ? (
          <Card size="small" type="inner" title="解析失败信息">
            <Descriptions size="small" column={1} bordered>
              <Descriptions.Item label="文档 ID">{String(payload.documentId ?? '—')}</Descriptions.Item>
              <Descriptions.Item label="版本 ID">{String(payload.revisionId ?? '—')}</Descriptions.Item>
              <Descriptions.Item label="错误码">{String(payload.errorCode ?? '—')}</Descriptions.Item>
              <Descriptions.Item label="失败原因">{String(payload.reason ?? '—')}</Descriptions.Item>
            </Descriptions>
            <div style={{ marginTop: 8 }}>
              <JsonBlock value={payload.meta ?? {}} maxHeight={180} />
            </div>
          </Card>
        ) : null}

        <div>
          <Typography.Text strong>处理意见（comment，可选）</Typography.Text>
          <textarea
            aria-label="处理意见"
            value={comment}
            onChange={(e) => setComment(e.target.value)}
            rows={2}
            style={{ width: '100%', marginTop: 4, padding: 8, borderRadius: 6, border: '1px solid rgba(128,128,128,0.35)', background: 'transparent', color: 'inherit' }}
            placeholder="填写审核说明"
          />
        </div>
        {isRelation ? (
          <Alert
            type="info"
            showIcon
            message="关系纠偏说明"
            description="确认关系时可同时提交 relationType / reverseDirection / confidence 进行纠偏，后端会更新关系并写入 outbox 同步图谱索引；选择“拒绝”则仅标记为 REJECTED。"
          />
        ) : null}
        {isParseFail ? (
          <Alert
            type="info"
            showIcon
            message={isChunkValidation ? '切分校验未通过' : '解析失败复核'}
            description={
              isChunkValidation
                ? '“通过并重置为已解析”会将 revision 状态重置为 PARSED（不重新解析原文），随后需重新发起构建以重新切分。'
                : '“重新解析”会由后端使用已存储的原始文件重新执行解析流程，并将复核结论记为通过。'
            }
          />
        ) : null}
        {task.status === 'RESOLVED' ? (
          <Alert type="success" showIcon message={`已处理：${REVIEW_DECISION_LABELS[task.decision || ''] || task.decision}（${task.operator || '—'}，${formatDateTime(task.resolvedAt)}）`} />
        ) : null}
      </Space>
    </Modal>
  );
}

function ReviewTasksTab() {
  const [page, setPage] = useState(0);
  const [size, setSize] = useState(10);
  const [statusFilter, setStatusFilter] = useState('PENDING');
  const [typeFilter, setTypeFilter] = useState<string | undefined>();
  const [active, setActive] = useState<ReviewTask | null>(null);

  const { data, isLoading, error, refetch } = useQuery({
    queryKey: queryKeys.reviewTasks({ status: statusFilter === 'ALL' ? '' : statusFilter, type: typeFilter ?? '' }, { page, size }),
    queryFn: () => reviewApi.listTasks({ status: statusFilter === 'ALL' ? undefined : statusFilter, type: typeFilter }, { page, size }),
  });

  const payloadSummary = (task: ReviewTask): string => {
    const p = task.payload || {};
    if (task.type === 'ENTITY_MERGE') return `${p.sourceName ?? p.sourceEntityId ?? ''} ↔ ${p.targetName ?? p.targetEntityId ?? ''}（${p.reason ?? '候选合并'}）`;
    if (task.type === 'GRAPH_RELATION') return `${p.sourceName ?? ''} -[${p.type ?? ''}]-> ${p.targetName ?? ''}（${p.reason ?? ''}）`;
    if (task.type === 'PARSE_FAIL') return `${p.errorCode ?? ''} ${truncateText(String(p.reason ?? ''), 60)}`;
    return JSON.stringify(p);
  };

  return (
    <Card
      size="small"
      title="人工复核队列（实体合并 / 关系审核 / 解析失败，F-REV-02 / 03 / 04）"
      extra={
        <Space>
          <Select
            style={{ width: 140 }}
            value={statusFilter}
            onChange={(v) => { setStatusFilter(v); setPage(0); }}
            options={[
              { value: 'PENDING', label: '待处理' },
              { value: 'RESOLVED', label: '已处理' },
              { value: 'ALL', label: '全部' },
            ]}
          />
          <Select
            allowClear
            style={{ width: 180 }}
            placeholder="按类型筛选"
            value={typeFilter}
            onChange={(v) => { setTypeFilter(v); setPage(0); }}
            options={Object.entries(REVIEW_TYPE_LABELS).map(([value, label]) => ({ value, label }))}
          />
          <Button size="small" icon={<ReloadOutlined />} onClick={() => void refetch()}>
            刷新
          </Button>
        </Space>
      }
    >
      {error ? (
        <ErrorState error={error} onRetry={() => void refetch()} />
      ) : (
        <DataTable<ReviewTask>
          tableKey="review-tasks"
          rowKey="id"
          loading={isLoading}
          dataSource={data?.items ?? []}
          scroll={{ x: 1200 }}
          emptyText={<EmptyState title="没有复核任务" description="解析失败、实体合并候选与待确认关系会自动进入复核队列。" />}
          pagination={{
            current: page + 1,
            pageSize: size,
            total: data?.total ?? 0,
            showSizeChanger: true,
            onChange: (p, s) => { setPage(p - 1); setSize(s); },
            showTotal: (t) => `共 ${t} 条`,
          }}
          columns={[
            { title: '类型', dataIndex: 'type', width: 140, render: (v: string) => <Tag color={v === 'PARSE_FAIL' ? 'red' : v === 'ENTITY_MERGE' ? 'blue' : 'purple'}>{REVIEW_TYPE_LABELS[v] || v}</Tag> },
            { title: '目标', key: 'target', width: 200, render: (_, r) => <span className="mono" style={{ fontSize: 11 }}>{r.targetType}:{truncateText(r.targetId || '', 18)}</span> },
            { title: '摘要', key: 'summary', width: 340, render: (_, r) => <Typography.Text ellipsis={{ tooltip: payloadSummary(r) }} style={{ maxWidth: 320 }}>{payloadSummary(r)}</Typography.Text> },
            { title: '状态', dataIndex: 'status', width: 100, render: (v: string) => <StatusTag status={v} labels={{ PENDING: '待处理', RESOLVED: '已处理' }} /> },
            { title: '结论', dataIndex: 'decision', width: 100, render: (v: string | null) => (v ? REVIEW_DECISION_LABELS[v] || v : '—') },
            { title: '创建时间', dataIndex: 'createdAt', width: 170, render: (v: string) => formatDateTime(v) },
            {
              title: '操作',
              key: 'actions',
              width: 100,
              fixed: 'right',
              render: (_, r) => (
                <Button size="small" type="link" onClick={() => setActive(r)}>
                  {r.status === 'PENDING' ? '处理' : '查看'}
                </Button>
              ),
            },
          ]}
        />
      )}
      <TaskResolveModal task={active} onClose={() => setActive(null)} />
    </Card>
  );
}

// ---------- 对账差异 ----------

function ReconcileTab() {
  const { message, modal } = App.useApp();
  const canWrite = usePermission('ops:write');
  const queryClient = useQueryClient();
  const [page, setPage] = useState(0);
  const [size, setSize] = useState(10);
  const [storeFilter, setStoreFilter] = useState<string | undefined>();
  const [diffTypeFilter, setDiffTypeFilter] = useState<string | undefined>();
  const [statusFilter, setStatusFilter] = useState<string | undefined>();
  const [selected, setSelected] = useState<React.Key[]>([]);
  const [runDiffs, setRunDiffs] = useState<{ runId: string; items: ReconcileDiff[] } | null>(null);
  const [ignoreTargets, setIgnoreTargets] = useState<ReconcileDiff[]>([]);
  const [ignoreNote, setIgnoreNote] = useState('');

  const { data, isLoading, error, refetch } = useQuery({
    queryKey: queryKeys.reconcileDiffs({ page, size }),
    queryFn: () => opsApi.listDiffs({ page, size }),
  });
  const { data: history } = useQuery({
    queryKey: queryKeys.reconcileHistory({ page: 0, size: 10 }),
    queryFn: () => opsApi.listReconcileHistory({ page: 0, size: 10 }),
  });

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['reconcile-diffs'] });
    void queryClient.invalidateQueries({ queryKey: ['reconcile-history'] });
    void queryClient.invalidateQueries({ queryKey: ['metrics'] });
    void queryClient.invalidateQueries({ queryKey: ['metrics-summary'] });
    void queryClient.invalidateQueries({ queryKey: ['index-health'] });
  };

  const repairMutation = useMutation({
    mutationFn: (diff: ReconcileDiff) => opsApi.repairDiff(diff.id),
    onSuccess: (res, diff) => {
      if (res.alreadyRepaired) void message.info('该差异已修复');
      else if (res.repaired) void message.success(`已触发定向修复（${res.storeType || diff.store_type}，快照 ${res.snapshotId || '—'}），差异已标记为已修复`);
      else void message.warning('修复事件已入队但尚未投递成功，请稍后在死信中重试');
      invalidate();
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message),
  });

  const batchMutation = useMutation({
    mutationFn: async (targets: ReconcileDiff[]) => {
      const results: Array<{ id: string; ok: boolean; repaired?: boolean; error?: string }> = [];
      for (const diff of targets) {
        try {
          const res = await opsApi.repairDiff(diff.id);
          results.push({ id: diff.id, ok: true, repaired: res.repaired });
        } catch (err) {
          results.push({ id: diff.id, ok: false, error: err instanceof ApiError ? errorMessage(err.code, err.message) : String(err) });
        }
      }
      return results;
    },
    onSuccess: (results) => {
      const ok = results.filter((r) => r.ok).length;
      const repaired = results.filter((r) => r.repaired).length;
      const failed = results.filter((r) => !r.ok);
      if (failed.length === 0) void message.success(`已逐条修复 ${ok} 条差异（${repaired} 条已立即完成，其余入队投递）`);
      else void message.warning(`修复成功 ${ok} 条，失败 ${failed.length} 条：${failed[0].error}`);
      setSelected([]);
      invalidate();
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message),
  });

  const ignoreMutation = useMutation({
    mutationFn: async ({ ids, note }: { ids: string[]; note?: string }) => {
      if (ids.length === 1) {
        const res = await opsApi.ignoreDiff(ids[0], note);
        return {
          total: 1,
          ignored: 1,
          results: [{ diffId: ids[0], status: res.status || 'IGNORED' }],
        };
      }
      return opsApi.ignoreDiffBatch(ids, note);
    },
    onSuccess: (result) => {
      const failed = result.results.filter((r) => r.error || r.status === 'ERROR');
      if (failed.length === 0) {
        void message.success(`已忽略 ${result.ignored} 条对账差异`);
      } else {
        void message.warning(`批量忽略完成：共 ${result.total} 条，成功 ${result.ignored} 条，失败 ${failed.length} 条（${failed[0].error || failed[0].status}）`);
      }
      setSelected([]);
      setIgnoreTargets([]);
      setIgnoreNote('');
      invalidate();
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message || '忽略失败'),
  });

  const rows = (data?.items ?? []).filter(
    (d) =>
      (!storeFilter || d.store_type === storeFilter) &&
      (!diffTypeFilter || d.diff_type === diffTypeFilter) &&
      (!statusFilter || d.status === statusFilter),
  );

  const confirmBatchRepair = () => {
    const targets = rows.filter((r) => selected.includes(r.id));
    if (targets.length === 0) return;
    modal.confirm({
      title: `确认修复选中的 ${targets.length} 条差异？`,
      content: `将逐条调用 POST /api/reconcile/diffs/{id}/repair：图谱差异触发 GRAPH_REBUILD，向量/倒排差异触发 RECONCILE_REPAIR 并按快照定向重建；涉及存储：${Array.from(new Set(targets.map((t) => STORE_TYPE_LABELS[t.store_type] || t.store_type))).join('、')}。`,
      okText: `确认修复 ${targets.length} 条`,
      onOk: async () => {
        await batchMutation.mutateAsync(targets);
      },
    });
  };

  return (
    <Space direction="vertical" size={12} style={{ width: '100%' }}>
      <Card
        size="small"
        title="对账差异（F-REV-05）"
        extra={
          <Space>
            <Select allowClear style={{ width: 140 }} placeholder="存储类型" value={storeFilter} onChange={setStoreFilter} options={Object.entries(STORE_TYPE_LABELS).map(([value, label]) => ({ value, label }))} />
            <Select allowClear style={{ width: 140 }} placeholder="差异类型" value={diffTypeFilter} onChange={setDiffTypeFilter} options={Object.entries(DIFF_TYPE_LABELS).map(([value, label]) => ({ value, label }))} />
            <Select
              allowClear
              style={{ width: 160 }}
              placeholder="是否已修复"
              value={statusFilter}
              onChange={setStatusFilter}
              options={[
                { value: 'OPEN', label: '未修复（待修复）' },
                { value: 'REPAIRED', label: '已修复' },
                { value: 'IGNORED', label: '已忽略' },
                { value: 'CLOSED', label: '已关闭' },
              ]}
            />
            {canWrite ? (
              <>
                <Button danger disabled={selected.length === 0} loading={batchMutation.isPending} onClick={confirmBatchRepair}>
                  批量修复（{selected.length}）
                </Button>
                <Button
                  disabled={selected.length === 0}
                  loading={ignoreMutation.isPending}
                  onClick={() => {
                    setIgnoreTargets(rows.filter((r) => selected.includes(r.id)));
                    setIgnoreNote('');
                  }}
                >
                  批量忽略（{selected.length}）
                </Button>
              </>
            ) : (
              <Tag>只读角色</Tag>
            )}
            <Button icon={<ReloadOutlined />} onClick={() => void refetch()}>
              刷新
            </Button>
          </Space>
        }
      >
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 8 }}
          message="修复接口说明"
          description="单条修复调用 POST /api/reconcile/diffs/{id}/repair（按差异所属存储与快照触发 GRAPH_REBUILD 或 RECONCILE_REPAIR，并在投递成功后标记已修复）；批量修复逐条调用同一接口并汇总结果，单条失败不会中断其余差异。"
        />
        {error ? (
          <ErrorState error={error} onRetry={() => void refetch()} />
        ) : (
          <DataTable<ReconcileDiff>
            tableKey="reconcile-diffs"
            rowKey="id"
            loading={isLoading}
            dataSource={rows}
            scroll={{ x: 1250 }}
            rowSelection={{ selectedRowKeys: selected, onChange: setSelected, getCheckboxProps: (r) => ({ disabled: r.status !== 'OPEN' }) }}
            emptyText={<EmptyState title="没有对账差异" description="三套存储当前一致；可点击“批量修复”旁的触发入口或运营看板“触发对账”重新核对。" />}
            pagination={{
              current: page + 1,
              pageSize: size,
              total: data?.total ?? 0,
              showSizeChanger: true,
              onChange: (p, s) => { setPage(p - 1); setSize(s); },
              showTotal: (t) => `共 ${t} 条差异`,
            }}
            columns={[
              { title: '存储', dataIndex: 'store_type', width: 100, render: (v: string) => <Tag>{STORE_TYPE_LABELS[v] || v}</Tag> },
              { title: '差异类型', dataIndex: 'diff_type', width: 110, render: (v: string) => <Tag color={v === 'MISSING' ? 'red' : v === 'EXTRA' ? 'orange' : 'blue'}>{DIFF_TYPE_LABELS[v] || v}</Tag> },
              { title: '文档 ID', dataIndex: 'document_id', width: 180, render: (v: string | null) => (v ? <span className="mono" style={{ fontSize: 11 }}>{truncateText(v, 18)}</span> : '—') },
              { title: '版本 ID', dataIndex: 'revision_id', width: 180, render: (v: string | null) => (v ? <span className="mono" style={{ fontSize: 11 }}>{truncateText(v, 18)}</span> : '—') },
              { title: '状态', dataIndex: 'status', width: 100, render: (v: string) => <StatusTag status={v} labels={{ OPEN: '待修复', REPAIRED: '已修复', CLOSED: '已关闭', IGNORED: '已忽略' }} /> },
              { title: '影响范围', dataIndex: 'detail', width: 220, render: (v: string | null) => (v ? <Typography.Text ellipsis={{ tooltip: v }} style={{ maxWidth: 200 }}>{v}</Typography.Text> : '—') },
              { title: '修复时间', dataIndex: 'repaired_at', width: 170, render: (v: string | null) => (v ? formatDateTime(v) : '—') },
              {
                title: '操作',
                key: 'actions',
                width: 150,
                fixed: 'right',
                render: (_, r) =>
                  r.status === 'OPEN' && canWrite ? (
                    <Space size={0}>
                      <Button
                        size="small"
                        type="link"
                        loading={repairMutation.isPending && repairMutation.variables?.id === r.id}
                        onClick={() => repairMutation.mutate(r)}
                      >
                        修复
                      </Button>
                      <Button
                        size="small"
                        type="link"
                        icon={<StopOutlined />}
                        onClick={() => {
                          setIgnoreTargets([r]);
                          setIgnoreNote('');
                        }}
                      >
                        忽略
                      </Button>
                    </Space>
                  ) : (
                    <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                      {r.status === 'IGNORED' ? '已忽略' : r.status === 'CLOSED' ? '已关闭' : '已修复'}
                    </Typography.Text>
                  ),
              },
            ]}
          />
        )}
      </Card>

      <Card size="small" title="对账历史（GET /api/reconcile/history）">
        <Table
          size="small"
          rowKey="id"
          loading={!history}
          dataSource={history?.items ?? []}
          pagination={false}
          columns={[
            { title: '运行 ID', dataIndex: 'id', width: 220, render: (v: string) => <span className="mono" style={{ fontSize: 11 }}>{v}</span> },
            { title: '知识空间', dataIndex: 'kb_id', width: 180, render: (v: string | null) => v || '全部' },
            { title: '状态', dataIndex: 'status', width: 100, render: (v: string) => <StatusTag status={v} /> },
            { title: '开始时间', dataIndex: 'started_at', width: 170, render: (v: string) => formatDateTime(v) },
            { title: '结束时间', dataIndex: 'finished_at', width: 170, render: (v: string | null) => (v ? formatDateTime(v) : '—') },
            { title: '差异数', dataIndex: 'diff_count', width: 90 },
            {
              title: '操作',
              key: 'actions',
              render: (_, r) => (
                <Button
                  size="small"
                  type="link"
                  onClick={async () => {
                    const items = await opsApi.listRunDiffs(r.id);
                    setRunDiffs({ runId: r.id, items });
                  }}
                >
                  查看差异
                </Button>
              ),
            },
          ]}
        />
      </Card>

      <Modal
        title={runDiffs ? `运行 ${runDiffs.runId} 的差异（${runDiffs.items.length}）` : '运行差异'}
        open={runDiffs !== null}
        onCancel={() => setRunDiffs(null)}
        footer={<Button onClick={() => setRunDiffs(null)}>关闭</Button>}
        width={820}
        destroyOnHidden
      >
        <JsonBlock value={runDiffs?.items ?? []} maxHeight={420} />
      </Modal>

      <Modal
        title={`忽略 ${ignoreTargets.length} 条对账差异`}
        open={ignoreTargets.length > 0}
        onCancel={() => {
          setIgnoreTargets([]);
          setIgnoreNote('');
        }}
        onOk={() => ignoreMutation.mutate({ ids: ignoreTargets.map((t) => t.id), note: ignoreNote.trim() || undefined })}
        okText="确认忽略"
        confirmLoading={ignoreMutation.isPending}
        destroyOnHidden
      >
        <Typography.Paragraph type="secondary">
          忽略只会把差异标记为已忽略并停止计入三端不一致指标，不会修改向量、倒排或图谱数据；适用于已清理旧快照或确认无需修复的历史差异。
        </Typography.Paragraph>
        <Input.TextArea
          rows={3}
          maxLength={200}
          showCount
          placeholder="处理说明（可选）"
          value={ignoreNote}
          onChange={(e) => setIgnoreNote(e.target.value)}
        />
      </Modal>
    </Space>
  );
}

/** Review center (F-REV-01..05). */
export default function ReviewCenterPage() {
  return (
    <div>
      <PageHeader
        title="复核中心"
        description="死信重投与巡检、实体合并 / 关系 / 解析失败人工复核、对账差异修复。"
        breadcrumb={[{ title: '运营' }, { title: '复核中心' }]}
      />
      <Tabs
        defaultActiveKey="dlq"
        items={[
          { key: 'dlq', label: '死信处理', children: <DeadLettersTab /> },
          { key: 'tasks', label: '人工复核队列', children: <ReviewTasksTab /> },
          { key: 'reconcile', label: '对账差异修复', children: <ReconcileTab /> },
        ]}
      />
    </div>
  );
}
