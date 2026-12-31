import { useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert,
  App,
  Button,
  Card,
  Checkbox,
  Col,
  Descriptions,
  Drawer,
  Input,
  Row,
  Select,
  Space,
  Statistic,
  Table,
  Tabs,
  Tag,
  Typography,
} from 'antd';
import { ExpandOutlined, NodeIndexOutlined, ReloadOutlined, SwapOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useParams } from 'react-router-dom';
import { ApiError } from '@/api/client';
import { RELATION_SHORT_LABELS, RELATION_TYPE_LABELS, errorMessage } from '@/api/dictionaries';
import { graphApi } from '@/api/endpoints/graph';
import { kbApi } from '@/api/endpoints/kb';
import { CopyableText } from '@/components/common/CopyableText';
import { EmptyState } from '@/components/common/EmptyState';
import { ErrorState } from '@/components/common/ErrorState';
import { RawText } from '@/components/common/JsonBlock';
import { LoadingBlock } from '@/components/common/LoadingBlock';
import { PageHeader } from '@/components/common/PageHeader';
import { StatusTag } from '@/components/common/StatusTag';
import { GraphCanvas, type GraphEdgeDatum, type GraphNodeDatum } from '@/components/graph/GraphCanvas';
import { usePermission } from '@/hooks/usePermission';
import { formatDateTime, formatRate, truncateText } from '@/utils/format';
import { queryKeys } from '@/utils/queryKeys';
import type {
  GraphOverviewEdge,
  GraphOverviewNode,
  GraphQualityAnnotation,
  GraphQualityEntitySample,
  GraphQualityRelationSample,
  GraphRelationDetail,
  GraphRelationSummary,
} from '@/api/types';

const TYPE_COLORS = ['#2563eb', '#16a34a', '#d97706', '#9333ea', '#0891b2', '#dc2626', '#4f46e5', '#65a30d'];
const DEFAULT_MAX_HOPS = 3;
const DEFAULT_MAX_NODES = 300;

function edgeLabel(type: string): string {
  return RELATION_SHORT_LABELS[type] || type;
}

function toNodeDatum(n: GraphOverviewNode): GraphNodeDatum {
  return { id: n.id, label: n.canonicalName, type: n.type || '未分类', degree: n.degree };
}

function toEdgeDatum(e: GraphOverviewEdge): GraphEdgeDatum {
  return { id: e.id, source: e.sourceId, target: e.targetId, label: edgeLabel(e.type), type: e.type, confidence: e.confidence };
}

// ---------- 关系详情抽屉（图谱、关系页签、质量页签共用） ----------

function RelationDetailDrawer({
  relationId,
  onClose,
  onLocate,
}: {
  relationId: string | null;
  onClose: () => void;
  onLocate: (detail: GraphRelationDetail) => void;
}) {
  const detailQuery = useQuery({
    queryKey: queryKeys.graphRelation(relationId || 'none'),
    queryFn: () => graphApi.relation(relationId as string),
    enabled: Boolean(relationId),
  });
  const detail = detailQuery.data;
  return (
    <Drawer
      open={relationId !== null}
      onClose={onClose}
      width={620}
      title={detail ? `关系详情 · ${detail.sourceName || detail.sourceId} → ${detail.targetName || detail.targetId}` : '关系详情'}
      extra={
        detail ? (
          <Button type="primary" size="small" icon={<NodeIndexOutlined />} onClick={() => onLocate(detail)}>
            在图中定位
          </Button>
        ) : null
      }
    >
      {detailQuery.isLoading ? (
        <Typography.Text>加载中…</Typography.Text>
      ) : detailQuery.error ? (
        <ErrorState error={detailQuery.error} onRetry={() => void detailQuery.refetch()} compact />
      ) : detail ? (
        <Space direction="vertical" size={12} style={{ width: '100%' }}>
          <Descriptions size="small" column={2} bordered>
            <Descriptions.Item label="关系 ID" span={2}>
              <CopyableText text={detail.id} label="关系 ID" />
            </Descriptions.Item>
            <Descriptions.Item label="源实体">
              <Space size={4}>
                <span>{detail.sourceName || detail.sourceId}</span>
                {detail.sourceEntity?.type ? <Tag>{detail.sourceEntity.type}</Tag> : null}
              </Space>
            </Descriptions.Item>
            <Descriptions.Item label="目标实体">
              <Space size={4}>
                <span>{detail.targetName || detail.targetId}</span>
                {detail.targetEntity?.type ? <Tag>{detail.targetEntity.type}</Tag> : null}
              </Space>
            </Descriptions.Item>
            <Descriptions.Item label="关系类型">{RELATION_TYPE_LABELS[detail.type] || detail.type}</Descriptions.Item>
            <Descriptions.Item label="方向">{detail.direction}</Descriptions.Item>
            <Descriptions.Item label="置信度">{formatRate(detail.confidence)}</Descriptions.Item>
            <Descriptions.Item label="审核状态">{detail.reviewStatus || '—'}</Descriptions.Item>
            <Descriptions.Item label="抽取渠道">{detail.extractionChannel || '—'}</Descriptions.Item>
            <Descriptions.Item label="快照">{detail.snapshotId || '—'}</Descriptions.Item>
            <Descriptions.Item label="来源 chunk" span={2}>
              {detail.sourceChunkId ? <CopyableText text={detail.sourceChunkId} label="来源 chunk" /> : '—'}
            </Descriptions.Item>
            <Descriptions.Item label="创建时间">{formatDateTime(detail.createdAt)}</Descriptions.Item>
            <Descriptions.Item label="更新时间">{formatDateTime(detail.updatedAt)}</Descriptions.Item>
          </Descriptions>

          <Typography.Title level={5}>来源 chunk 原文</Typography.Title>
          {detail.sourceChunk ? (
            <>
              <Space wrap size={6}>
                <Tag>文档 {truncateText(detail.sourceChunk.documentId, 14)}</Tag>
                <Tag>页码 {detail.sourceChunk.pageNo ?? '—'}</Tag>
                <Tag>章节 {detail.sourceChunk.sectionPath || '—'}</Tag>
              </Space>
              <RawText text={detail.sourceChunk.content} maxHeight={280} />
            </>
          ) : (
            <Alert type="info" showIcon message="来源 chunk 不存在或已被清理" description="关系记录保留 sourceChunkId，但对应切片可能已随文档删除或快照清理而移除。" />
          )}
        </Space>
      ) : null}
    </Drawer>
  );
}

// ---------- 关系列表页签（GET /api/graph/relations + /relations/{id} + 合并记录） ----------

function RelationsTab({ kbId, onOpenDetail }: { kbId: string; onOpenDetail: (id: string) => void }) {
  const { message, modal } = App.useApp();
  const canWrite = usePermission('graph:write');
  const queryClient = useQueryClient();
  const [page, setPage] = useState(0);
  const [size, setSize] = useState(10);
  const [keyword, setKeyword] = useState('');
  const [typeFilter, setTypeFilter] = useState<string | undefined>();
  const [statusFilter, setStatusFilter] = useState<string | undefined>();

  const relationsQuery = useQuery({
    queryKey: queryKeys.graphRelations(
      kbId,
      { q: keyword.trim(), type: typeFilter ?? '', reviewStatus: statusFilter ?? '' },
      { page, size },
    ),
    queryFn: () =>
      graphApi.relations(kbId, {
        q: keyword.trim() || undefined,
        type: typeFilter,
        reviewStatus: statusFilter,
        page,
        size,
      }),
    enabled: Boolean(kbId),
  });
  const mergesQuery = useQuery({
    queryKey: queryKeys.graphMerges(kbId),
    queryFn: () => graphApi.merges(kbId),
    enabled: Boolean(kbId),
  });

  const rollbackMutation = useMutation({
    mutationFn: (mergeId: string) => graphApi.rollbackMerge(mergeId),
    onSuccess: () => {
      void message.success('实体合并已回滚，源实体与别名已恢复');
      void queryClient.invalidateQueries({ queryKey: ['graph-merges', kbId] });
      void queryClient.invalidateQueries({ queryKey: ['graph-overview', kbId] });
      void queryClient.invalidateQueries({ queryKey: ['graph-quality'] });
      void queryClient.invalidateQueries({ queryKey: ['graph-relations'] });
      void queryClient.invalidateQueries({ queryKey: ['graph-quality-samples'] });
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message || '回滚失败'),
  });

  const confirmRollback = (mergeId: string, sourceName?: string, targetName?: string) => {
    modal.confirm({
      title: '确认回滚该实体合并？',
      content: `将恢复源实体「${sourceName || '—'}」并归还其别名，目标实体「${targetName || '—'}」不再包含该实体；关系端点已合并的部分不自动拆回。`,
      okText: '回滚合并',
      okButtonProps: { danger: true },
      onOk: async () => {
        await rollbackMutation.mutateAsync(mergeId);
      },
    });
  };

  return (
    <Space direction="vertical" size={12} style={{ width: '100%' }}>
      <Card
        size="small"
        title={`关系列表（${relationsQuery.data?.total ?? 0}）`}
        extra={
          <Space wrap>
            <Input.Search
              allowClear
              placeholder="搜索实体名 / 关系类型"
              style={{ width: 200 }}
              onSearch={(v) => {
                setKeyword(v);
                setPage(0);
              }}
              onChange={(e) => {
                if (!e.target.value) {
                  setKeyword('');
                  setPage(0);
                }
              }}
            />
            <Select
              allowClear
              style={{ width: 150 }}
              placeholder="关系类型"
              value={typeFilter}
              onChange={(v) => {
                setTypeFilter(v);
                setPage(0);
              }}
              options={Object.keys(RELATION_TYPE_LABELS).map((t) => ({ value: t, label: RELATION_SHORT_LABELS[t] || t }))}
            />
            <Select
              allowClear
              style={{ width: 120 }}
              placeholder="审核状态"
              value={statusFilter}
              onChange={(v) => {
                setStatusFilter(v);
                setPage(0);
              }}
              options={[
                { value: 'APPROVED', label: '已通过' },
                { value: 'PENDING', label: '待审核' },
                { value: 'REJECTED', label: '已拒绝' },
              ]}
            />
            <Button size="small" icon={<ReloadOutlined />} onClick={() => void relationsQuery.refetch()}>
              刷新
            </Button>
          </Space>
        }
      >
        {relationsQuery.error ? (
          <ErrorState error={relationsQuery.error} onRetry={() => void relationsQuery.refetch()} />
        ) : (
          <Table<GraphRelationSummary>
            size="small"
            rowKey="id"
            loading={relationsQuery.isLoading}
            dataSource={relationsQuery.data?.items ?? []}
            scroll={{ x: 1200 }}
            locale={{ emptyText: <EmptyState title="暂无关系" description="构建 GRAPH 阶段抽取实体关系后，可在此按条件检索全部关系。" /> }}
            pagination={{
              current: page + 1,
              pageSize: size,
              total: relationsQuery.data?.total ?? 0,
              showSizeChanger: true,
              pageSizeOptions: [10, 20, 50],
              showTotal: (t) => `共 ${t} 条关系`,
              onChange: (p, s) => {
                setPage(p - 1);
                setSize(s);
              },
            }}
            columns={[
              { title: '源实体', dataIndex: 'sourceName', width: 160, render: (v: string | null, r) => v || r.sourceId },
              { title: '关系类型', dataIndex: 'type', width: 140, render: (v: string) => <Tag>{RELATION_SHORT_LABELS[v] || v}</Tag> },
              { title: '目标实体', dataIndex: 'targetName', width: 160, render: (v: string | null, r) => v || r.targetId },
              { title: '置信度', dataIndex: 'confidence', width: 90, render: (v: number) => formatRate(v) },
              { title: '审核状态', dataIndex: 'reviewStatus', width: 110, render: (v: string | null) => (v ? <StatusTag status={v} /> : '—') },
              { title: '抽取渠道', dataIndex: 'extractionChannel', width: 100, render: (v: string | null) => v || '—' },
              {
                title: '来源 chunk',
                dataIndex: 'sourceChunkId',
                width: 150,
                render: (v: string | null) => (v ? <span className="mono" style={{ fontSize: 11 }}>{truncateText(v, 14)}</span> : '—'),
              },
              { title: '更新时间', dataIndex: 'updatedAt', width: 165, render: (v: string) => formatDateTime(v) },
              {
                title: '操作',
                key: 'actions',
                width: 90,
                fixed: 'right',
                render: (_, r) => (
                  <Button size="small" type="link" onClick={() => onOpenDetail(r.id)}>
                    详情
                  </Button>
                ),
              },
            ]}
          />
        )}
      </Card>

      <Card
        size="small"
        title={`实体合并记录与回滚（${mergesQuery.data?.length ?? 0}）`}
        extra={
          <Button size="small" icon={<ReloadOutlined />} onClick={() => void mergesQuery.refetch()}>
            刷新
          </Button>
        }
      >
        {mergesQuery.error ? (
          <ErrorState error={mergesQuery.error} onRetry={() => void mergesQuery.refetch()} compact />
        ) : (
          <Table
            size="small"
            rowKey="id"
            loading={mergesQuery.isLoading}
            dataSource={mergesQuery.data ?? []}
            pagination={{ pageSize: 5, hideOnSinglePage: true }}
            locale={{ emptyText: '暂无实体合并记录（在复核中心通过实体合并审核后生成）' }}
            columns={[
              {
                title: '源实体（被合并）',
                key: 'source',
                render: (_, r) => <span>{r.sourceName || r.source_entity_id}</span>,
              },
              {
                title: '目标实体',
                key: 'target',
                render: (_, r) => <span>{r.targetName || r.target_entity_id}</span>,
              },
              {
                title: '状态',
                dataIndex: 'status',
                width: 110,
                render: (v: string) => <Tag color={v === 'ROLLED_BACK' ? 'default' : 'green'}>{v === 'ROLLED_BACK' ? '已回滚' : '已合并'}</Tag>,
              },
              { title: '操作人', dataIndex: 'operator', width: 100, render: (v: string | null) => v || '—' },
              { title: '合并时间', dataIndex: 'created_at', width: 165, render: (v: string) => formatDateTime(v) },
              { title: '回滚时间', dataIndex: 'rolled_back_at', width: 165, render: (v: string | null) => (v ? formatDateTime(v) : '—') },
              {
                title: '操作',
                key: 'actions',
                width: 110,
                render: (_, r) =>
                  r.status === 'ROLLED_BACK' ? (
                    <Typography.Text type="secondary" style={{ fontSize: 12 }}>已回滚</Typography.Text>
                  ) : (
                    <Button
                      size="small"
                      type="link"
                      danger
                      disabled={!canWrite}
                      loading={rollbackMutation.isPending && rollbackMutation.variables === r.id}
                      onClick={() => confirmRollback(r.id, r.sourceName, r.targetName)}
                    >
                      回滚
                    </Button>
                  ),
              },
            ]}
          />
        )}
      </Card>
    </Space>
  );
}

// ---------- 质量评估与人工标注页签 ----------

interface AnnotationDraft {
  verdict?: 'CORRECT' | 'INCORRECT';
  directionCorrect?: boolean;
}

function QualityTab({ kbId, onOpenRelation }: { kbId: string; onOpenRelation: (id: string) => void }) {
  const { message } = App.useApp();
  const canWrite = usePermission('graph:write');
  const queryClient = useQueryClient();
  const [sampleSize, setSampleSize] = useState<number | undefined>();
  const [drafts, setDrafts] = useState<Record<string, AnnotationDraft>>({});

  const qualityQuery = useQuery({
    queryKey: [...queryKeys.graphQuality(kbId), sampleSize ?? null] as const,
    queryFn: () => graphApi.qualityResult(kbId, sampleSize),
    enabled: Boolean(kbId),
  });
  const samplesQuery = useQuery({
    queryKey: [...queryKeys.graphQualitySamples(kbId), sampleSize ?? null] as const,
    queryFn: () => graphApi.qualitySamples(kbId, sampleSize),
    enabled: Boolean(kbId),
  });

  const samples = samplesQuery.data;
  useEffect(() => {
    if (!samples) return;
    const next: Record<string, AnnotationDraft> = {};
    const seed = (type: string, id: string, annotation: GraphQualityAnnotation | null | undefined) => {
      if (!annotation) return;
      const verdict = annotation.verdict === 'CORRECT' || annotation.verdict === 'INCORRECT' ? annotation.verdict : undefined;
      next[`${type}:${id}`] = {
        verdict,
        directionCorrect: annotation.directionCorrect ?? annotation.direction_correct ?? undefined,
      };
    };
    samples.entities.forEach((e) => seed('ENTITY', e.targetId, e.annotation));
    samples.relations.forEach((r) => seed('RELATION', r.targetId, r.annotation));
    setDrafts(next);
  }, [samples]);

  const annotateMutation = useMutation({
    mutationFn: async () => {
      const annotations: GraphQualityAnnotation[] = [];
      for (const [key, draft] of Object.entries(drafts)) {
        if (!draft.verdict) continue;
        const [targetType, ...rest] = key.split(':');
        const targetId = rest.join(':');
        annotations.push({
          targetType,
          targetId,
          verdict: draft.verdict,
          directionCorrect: targetType === 'RELATION' ? draft.directionCorrect : undefined,
        });
      }
      return graphApi.annotateQuality(kbId, annotations);
    },
    onSuccess: (res) => {
      if (res.errors && res.errors.length > 0) {
        void message.warning(`已保存 ${res.saved} 条标注，${res.errors.length} 条失败：${res.errors[0]}`);
      } else {
        void message.success(`已保存 ${res.saved} 条人工标注`);
      }
      void queryClient.invalidateQueries({ queryKey: ['graph-quality'] });
      void queryClient.invalidateQueries({ queryKey: ['graph-quality-samples'] });
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message || '保存标注失败'),
  });

  const annotateRowMutation = useMutation({
    mutationFn: async (payload: { targetType: 'ENTITY' | 'RELATION'; targetId: string }) => {
      const draft = drafts[`${payload.targetType}:${payload.targetId}`];
      if (!draft?.verdict) throw new Error('请先选择人工结论（正确/错误）');
      return graphApi.annotateQuality(kbId, [
        {
          targetType: payload.targetType,
          targetId: payload.targetId,
          verdict: draft.verdict,
          directionCorrect: payload.targetType === 'RELATION' ? draft.directionCorrect : undefined,
        },
      ]);
    },
    onSuccess: (res) => {
      if (res.errors && res.errors.length > 0) void message.warning(`保存失败：${res.errors[0]}`);
      else void message.success('本行标注已保存');
      void queryClient.invalidateQueries({ queryKey: ['graph-quality'] });
      void queryClient.invalidateQueries({ queryKey: ['graph-quality-samples'] });
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message || '保存失败'),
  });

  const quality = qualityQuery.data;
  const rateCell = (rate: { numerator: number; denominator: number; rate: number | null } | undefined) =>
    rate ? `${rate.numerator}/${rate.denominator} = ${rate.rate === null ? '—' : formatRate(rate.rate)}` : '—';

  return (
    <Space direction="vertical" size={12} style={{ width: '100%' }}>
      <Card
        size="small"
        title="图谱质量评估（GET /api/graph/quality）"
        extra={
          <Space>
            <Select
              allowClear
              style={{ width: 140 }}
              placeholder="抽样数量"
              value={sampleSize}
              onChange={setSampleSize}
              options={[20, 50, 100].map((n) => ({ value: n, label: `抽样 ${n}` }))}
            />
            <Button size="small" icon={<ReloadOutlined />} onClick={() => { void qualityQuery.refetch(); void samplesQuery.refetch(); }}>
              刷新
            </Button>
          </Space>
        }
      >
        {qualityQuery.isLoading ? (
          <Typography.Text>加载质量评估…</Typography.Text>
        ) : qualityQuery.error ? (
          <ErrorState error={qualityQuery.error} onRetry={() => void qualityQuery.refetch()} compact />
        ) : quality ? (
          <>
            <Alert
              type={quality.humanAnnotated ? 'success' : 'info'}
              showIcon
              style={{ marginBottom: 10 }}
              message={quality.humanAnnotated ? '当前口径：人工标注优先' : '当前口径：自动评估（尚无人工标注）'}
              description={`抽样大小 ${quality.sampleSize}（按 kbId+id 稳定哈希抽样，非顺序截取）；实体抽样 ${quality.entitySampleSize}（已标注 ${quality.entityAnnotatedCount}），关系抽样 ${quality.relationSampleSize}（已标注 ${quality.relationAnnotatedCount}）。人工标注存在时准确率按人工结论计算，未标注样本计为不正确。`}
            />
            <Row gutter={12}>
              <Col span={6}>
                <Statistic title="实体准确率" value={rateCell(quality.entityAccuracy)} valueStyle={{ fontSize: 15 }} />
              </Col>
              <Col span={6}>
                <Statistic title="关系准确率" value={rateCell(quality.relationAccuracy)} valueStyle={{ fontSize: 15 }} />
              </Col>
              <Col span={6}>
                <Statistic title="方向错误率" value={rateCell(quality.directionErrorRate)} valueStyle={{ fontSize: 15 }} />
              </Col>
              <Col span={6}>
                <Statistic title="方向错误关系数" value={quality.directionErrorRelationIds?.length ?? 0} valueStyle={{ fontSize: 18 }} />
              </Col>
            </Row>
            {quality.directionErrorRelationIds && quality.directionErrorRelationIds.length > 0 ? (
              <div style={{ marginTop: 8 }}>
                <Typography.Text type="secondary">方向错误关系（点击查看详情）：</Typography.Text>
                <Space wrap size={4}>
                  {quality.directionErrorRelationIds.slice(0, 12).map((id) => (
                    <Button key={id} size="small" type="link" style={{ paddingInline: 2 }} onClick={() => onOpenRelation(id)}>
                      {truncateText(id, 14)}
                    </Button>
                  ))}
                </Space>
              </div>
            ) : null}
          </>
        ) : null}
      </Card>

      <Card
        size="small"
        title="质量抽样与人工标注（GET /api/graph/quality/samples · POST /api/graph/quality/annotations）"
        extra={
          <Button
            type="primary"
            size="small"
            loading={annotateMutation.isPending}
            disabled={!canWrite || !Object.values(drafts).some((d) => d.verdict)}
            onClick={() => annotateMutation.mutate()}
          >
            提交人工标注
          </Button>
        }
      >
        {samplesQuery.isLoading ? (
          <Typography.Text>加载抽样…</Typography.Text>
        ) : samplesQuery.error ? (
          <ErrorState error={samplesQuery.error} onRetry={() => void samplesQuery.refetch()} compact />
        ) : samples ? (
          <Space direction="vertical" size={12} style={{ width: '100%' }}>
            <Typography.Text strong>实体抽样（{samples.entitySampleSize}）</Typography.Text>
            <Table<GraphQualityEntitySample>
              size="small"
              rowKey="targetId"
              dataSource={samples.entities}
              pagination={false}
              scroll={{ x: 900 }}
              locale={{ emptyText: '暂无实体样本' }}
              columns={[
                { title: '实体', dataIndex: 'canonicalName', width: 180 },
                { title: '类型', dataIndex: 'type', width: 110, render: (v: string | null) => v || '未分类' },
                { title: '别名', dataIndex: 'aliases', render: (v: string[]) => (v && v.length > 0 ? v.map((a) => <Tag key={a}>{a}</Tag>) : '—') },
                { title: '实体 ID', dataIndex: 'targetId', width: 190, render: (v: string) => <span className="mono" style={{ fontSize: 11 }}>{truncateText(v, 18)}</span> },
                {
                  title: '人工结论',
                  key: 'verdict',
                  width: 160,
                  render: (_, r) => (
                    <Select
                      style={{ width: 130 }}
                      allowClear
                      placeholder="未标注"
                      value={drafts[`ENTITY:${r.targetId}`]?.verdict}
                      onChange={(v) =>
                        setDrafts((prev) => ({
                          ...prev,
                          [`ENTITY:${r.targetId}`]: { ...prev[`ENTITY:${r.targetId}`], verdict: v as AnnotationDraft['verdict'] },
                        }))
                      }
                      options={[
                        { value: 'CORRECT', label: '正确 CORRECT' },
                        { value: 'INCORRECT', label: '错误 INCORRECT' },
                      ]}
                    />
                  ),
                },
                {
                  title: '操作',
                  key: 'actions',
                  width: 80,
                  render: (_, r) => (
                    <Button
                      size="small"
                      type="link"
                      disabled={!canWrite}
                      loading={annotateRowMutation.isPending && annotateRowMutation.variables?.targetId === r.targetId}
                      onClick={() => annotateRowMutation.mutate({ targetType: 'ENTITY', targetId: r.targetId })}
                    >
                      保存
                    </Button>
                  ),
                },
              ]}
            />

            <Typography.Text strong>关系抽样（{samples.relationSampleSize}）</Typography.Text>
            <Table<GraphQualityRelationSample>
              size="small"
              rowKey="targetId"
              dataSource={samples.relations}
              pagination={false}
              scroll={{ x: 1200 }}
              locale={{ emptyText: '暂无关系样本' }}
              columns={[
                {
                  title: '三元组',
                  key: 'triple',
                  width: 320,
                  render: (_, r) => (
                    <Space size={4} wrap>
                      <Tag color="blue">{r.sourceName || r.sourceId}</Tag>
                      <Tag>{RELATION_SHORT_LABELS[r.relationType] || r.relationType}</Tag>
                      <Tag color="purple">{r.targetName || r.targetEntityId}</Tag>
                    </Space>
                  ),
                },
                { title: '置信度', dataIndex: 'confidence', width: 90, render: (v: number) => formatRate(v) },
                {
                  title: '来源 chunk',
                  dataIndex: 'sourceChunkId',
                  width: 160,
                  render: (v: string | null) => (v ? <span className="mono" style={{ fontSize: 11 }}>{truncateText(v, 14)}</span> : '—'),
                },
                {
                  title: '人工结论',
                  key: 'verdict',
                  width: 160,
                  render: (_, r) => (
                    <Select
                      style={{ width: 130 }}
                      allowClear
                      placeholder="未标注"
                      value={drafts[`RELATION:${r.targetId}`]?.verdict}
                      onChange={(v) =>
                        setDrafts((prev) => ({
                          ...prev,
                          [`RELATION:${r.targetId}`]: { ...prev[`RELATION:${r.targetId}`], verdict: v as AnnotationDraft['verdict'] },
                        }))
                      }
                      options={[
                        { value: 'CORRECT', label: '正确 CORRECT' },
                        { value: 'INCORRECT', label: '错误 INCORRECT' },
                      ]}
                    />
                  ),
                },
                {
                  title: '方向正确',
                  key: 'direction',
                  width: 120,
                  render: (_, r) => (
                    <Checkbox
                      checked={drafts[`RELATION:${r.targetId}`]?.directionCorrect ?? true}
                      onChange={(e) =>
                        setDrafts((prev) => ({
                          ...prev,
                          [`RELATION:${r.targetId}`]: { ...prev[`RELATION:${r.targetId}`], directionCorrect: e.target.checked },
                        }))
                      }
                    >
                      方向正确
                    </Checkbox>
                  ),
                },
                {
                  title: '操作',
                  key: 'actions',
                  width: 120,
                  render: (_, r) => (
                    <Space size={2}>
                      <Button
                        size="small"
                        type="link"
                        disabled={!canWrite}
                        loading={annotateRowMutation.isPending && annotateRowMutation.variables?.targetId === r.targetId}
                        onClick={() => annotateRowMutation.mutate({ targetType: 'RELATION', targetId: r.targetId })}
                      >
                        保存
                      </Button>
                      <Button size="small" type="link" onClick={() => onOpenRelation(r.targetId)}>
                        详情
                      </Button>
                    </Space>
                  ),
                },
              ]}
            />
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              标注按 (kb_id, target_type, target_id) 覆盖保存；提交后质量评估切换为人工标注口径：准确率按已标注样本计算，未标注样本仅计入覆盖率。
            </Typography.Text>
          </Space>
        ) : null}
      </Card>
    </Space>
  );
}

/** Knowledge graph page (F-GRAPH-01..05). */
export default function GraphPage() {
  const { kbId = '' } = useParams();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [activeTab, setActiveTab] = useState('graph');
  const [maxNodes, setMaxNodes] = useState(DEFAULT_MAX_NODES);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [canvasNodes, setCanvasNodes] = useState<Record<string, GraphNodeDatum>>({});
  const [canvasEdges, setCanvasEdges] = useState<Record<string, GraphEdgeDatum>>({});
  const [selectedTypes, setSelectedTypes] = useState<string[] | null>(null);
  const [selectedEdgeTypes, setSelectedEdgeTypes] = useState<string[] | null>(null);
  const [focusOnly, setFocusOnly] = useState(false);
  const [showLabels, setShowLabels] = useState(true);
  const [hops, setHops] = useState(1);
  const [maxHops, setMaxHops] = useState(DEFAULT_MAX_HOPS);
  const [pathFrom, setPathFrom] = useState<string | undefined>();
  const [pathTo, setPathTo] = useState<string | undefined>();
  const [pathResult, setPathResult] = useState<{ found: boolean; hops: number; names: string[] } | null>(null);
  const [highlightNodeIds, setHighlightNodeIds] = useState<string[]>([]);
  const [highlightEdgeIds, setHighlightEdgeIds] = useState<string[]>([]);
  const [focusRequest, setFocusRequest] = useState<{ id: string; seq: number } | null>(null);
  const [resetSignal, setResetSignal] = useState(0);
  const [relationDetailId, setRelationDetailId] = useState<string | null>(null);
  const focusSeq = useRef(0);

  const { data: kb } = useQuery({ queryKey: queryKeys.kb(kbId), queryFn: () => kbApi.get(kbId), enabled: Boolean(kbId) });
  const overviewQuery = useQuery({
    queryKey: queryKeys.graphOverview(kbId, maxNodes),
    queryFn: () => graphApi.overview(kbId, maxNodes, maxNodes * 3),
    enabled: Boolean(kbId),
    staleTime: 60_000,
  });
  const overview = overviewQuery.data;
  const entities = useMemo(() => overview?.nodes ?? [], [overview]);

  // 初始画布数据来自概览接口（实体 + 已通过的关系），不像旧页面那样
  // 只加载孤立的实体节点。
  useEffect(() => {
    if (!overview) return;
    const nextNodes: Record<string, GraphNodeDatum> = {};
    for (const n of overview.nodes) {
      nextNodes[n.id] = toNodeDatum(n);
    }
    setCanvasNodes(nextNodes);
    const nextEdges: Record<string, GraphEdgeDatum> = {};
    for (const e of overview.edges) {
      nextEdges[e.id] = toEdgeDatum(e);
    }
    setCanvasEdges(nextEdges);
    setSelectedId((prev) => (prev && nextNodes[prev] ? prev : null));
  }, [overview]);

  const typeColorMap = useMemo(() => {
    const types = Array.from(new Set(Object.values(canvasNodes).map((n) => n.type || '未分类'))).sort();
    return Object.fromEntries(types.map((t, i) => [t, TYPE_COLORS[i % TYPE_COLORS.length]])) as Record<string, string>;
  }, [canvasNodes]);

  const visibleNodes = useMemo(() => {
    let list = Object.values(canvasNodes).filter((n) => !selectedTypes || selectedTypes.includes(n.type));
    if (focusOnly && selectedId) {
      const keep = new Set<string>([selectedId]);
      Object.values(canvasEdges).forEach((e) => {
        if (e.source === selectedId) keep.add(e.target);
        if (e.target === selectedId) keep.add(e.source);
      });
      list = list.filter((n) => keep.has(n.id));
    }
    return list;
  }, [canvasNodes, canvasEdges, selectedTypes, focusOnly, selectedId]);

  const visibleEdges = useMemo(() => {
    const nodeIds = new Set(visibleNodes.map((n) => n.id));
    return Object.values(canvasEdges).filter(
      (e) => nodeIds.has(e.source) && nodeIds.has(e.target) && (!selectedEdgeTypes || selectedEdgeTypes.includes(e.type)),
    );
  }, [canvasEdges, visibleNodes, selectedEdgeTypes]);

  const neighborQuery = useQuery({
    queryKey: queryKeys.graphNeighbors(kbId, selectedId || 'none'),
    queryFn: () => graphApi.neighbors(kbId, selectedId as string),
    enabled: Boolean(kbId) && Boolean(selectedId),
  });

  const expandMutation = useMutation({
    mutationFn: (payload: { id: string; hops: number }) => graphApi.expand(kbId, payload.id, payload.hops),
    onSuccess: (res) => {
      setMaxHops(res.maxHops ?? DEFAULT_MAX_HOPS);
      setCanvasNodes((prev) => {
        const next = { ...prev };
        for (const n of res.nodes) {
          next[n.id] = {
            id: n.id,
            label: n.canonicalName,
            type: n.type || '未分类',
            depth: n.depth,
            degree: prev[n.id]?.degree,
          };
        }
        return next;
      });
      setCanvasEdges((prev) => {
        const next = { ...prev };
        for (const e of res.edges) {
          next[e.relationId] = {
            id: e.relationId,
            source: e.sourceId,
            target: e.targetId,
            label: edgeLabel(e.type),
            type: e.type,
            confidence: e.confidence,
          };
        }
        return next;
      });
      setHighlightNodeIds(res.nodes.map((n) => n.id));
      setHighlightEdgeIds(res.edges.map((e) => e.relationId));
      void queryClient.invalidateQueries({ queryKey: ['graph-neighbors', kbId] });
      void message.success(`已扩展 ${res.hops} 跳：新增/更新节点 ${res.nodes.length} 个，关系 ${res.edges.length} 条（已高亮）`);
    },
    onError: (err: ApiError | Error) => {
      if (err instanceof ApiError && err.code === 'GRAPH_HOPS_EXCEEDED') {
        void message.warning(`跳数超过上限：后端允许最多 ${maxHops} 跳（GRAPH_HOPS_EXCEEDED）`);
      } else {
        void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message);
      }
    },
  });

  const pathMutation = useMutation({
    mutationFn: () => graphApi.path(kbId, pathFrom as string, pathTo as string),
    onSuccess: (res) => {
      setPathResult({ found: res.found, hops: Math.max(0, res.edges.length), names: res.nodes.map((n) => n.canonicalName) });
      if (res.found) {
        setCanvasNodes((prev) => {
          const next = { ...prev };
          for (const n of res.nodes) {
            next[n.id] = next[n.id] ?? { id: n.id, label: n.canonicalName, type: n.type || '未分类' };
          }
          return next;
        });
        setCanvasEdges((prev) => {
          const next = { ...prev };
          for (const e of res.edges) {
            next[e.relationId] = { id: e.relationId, source: e.sourceId, target: e.targetId, label: edgeLabel(e.type), type: e.type, confidence: e.confidence };
          }
          return next;
        });
        setHighlightNodeIds(res.nodes.map((n) => n.id));
        setHighlightEdgeIds(res.edges.map((e) => e.relationId));
        void message.success(`找到路径：${res.nodes.map((n) => n.canonicalName).join(' → ')}（已高亮）`);
      } else {
        setHighlightNodeIds([]);
        setHighlightEdgeIds([]);
        void message.info('两个实体之间不存在可达路径');
      }
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message),
  });

  const resetGraph = () => {
    if (!overview) return;
    const nextNodes: Record<string, GraphNodeDatum> = {};
    overview.nodes.forEach((n) => {
      nextNodes[n.id] = toNodeDatum(n);
    });
    const nextEdges: Record<string, GraphEdgeDatum> = {};
    overview.edges.forEach((e) => {
      nextEdges[e.id] = toEdgeDatum(e);
    });
    setCanvasNodes(nextNodes);
    setCanvasEdges(nextEdges);
    setSelectedTypes(null);
    setSelectedEdgeTypes(null);
    setSelectedId(null);
    setFocusOnly(false);
    setHighlightNodeIds([]);
    setHighlightEdgeIds([]);
    setPathResult(null);
    setResetSignal((n) => n + 1);
    void message.info('已重置为初始图谱视图');
  };

  const refreshAll = () => {
    setSelectedId(null);
    setFocusOnly(false);
    setHighlightNodeIds([]);
    setHighlightEdgeIds([]);
    setPathResult(null);
    void overviewQuery.refetch();
    void queryClient.invalidateQueries({ queryKey: ['graph-neighbors', kbId] });
    void queryClient.invalidateQueries({ queryKey: ['graph-relations', kbId] });
    void queryClient.invalidateQueries({ queryKey: ['graph-merges', kbId] });
    void queryClient.invalidateQueries({ queryKey: ['graph-quality'] });
    void message.info('正在刷新图谱数据（已展开的临时节点/边会重置为初始视图）');
  };

  const selectEntity = (id: string, focus: boolean) => {
    setSelectedId(id);
    if (focus) {
      focusSeq.current += 1;
      setFocusRequest({ id, seq: focusSeq.current });
    }
  };

  const locateRelation = (detail: GraphRelationDetail) => {
    setCanvasNodes((prev) => {
      const next = { ...prev };
      if (!next[detail.sourceId]) {
        next[detail.sourceId] = {
          id: detail.sourceId,
          label: detail.sourceName || detail.sourceEntity?.canonicalName || detail.sourceId,
          type: detail.sourceEntity?.type || '未分类',
        };
      }
      if (!next[detail.targetId]) {
        next[detail.targetId] = {
          id: detail.targetId,
          label: detail.targetName || detail.targetEntity?.canonicalName || detail.targetId,
          type: detail.targetEntity?.type || '未分类',
        };
      }
      return next;
    });
    setCanvasEdges((prev) => ({
      ...prev,
      [detail.id]: {
        id: detail.id,
        source: detail.sourceId,
        target: detail.targetId,
        label: edgeLabel(detail.type),
        type: detail.type,
        confidence: detail.confidence,
      },
    }));
    setActiveTab('graph');
    setSelectedId(detail.sourceId);
    setHighlightNodeIds([detail.sourceId, detail.targetId]);
    setHighlightEdgeIds([detail.id]);
    focusSeq.current += 1;
    setFocusRequest({ id: detail.sourceId, seq: focusSeq.current });
    setRelationDetailId(null);
  };

  const allTypes = useMemo(() => Array.from(new Set(Object.values(canvasNodes).map((n) => n.type))).sort(), [canvasNodes]);
  const allEdgeTypes = useMemo(() => Array.from(new Set(Object.values(canvasEdges).map((e) => e.type))).sort(), [canvasEdges]);
  const selectedEntity = selectedId ? canvasNodes[selectedId] ?? null : null;
  const relations = neighborQuery.data?.neighbors ?? [];

  const entityOptions = useMemo(
    () => entities.map((e) => ({ value: e.id, label: `${e.canonicalName}${e.type ? `（${e.type}）` : ''}${e.degree ? ` · ${e.degree} 条关系` : ''}` })),
    [entities],
  );

  const clearPath = () => {
    setPathResult(null);
    setHighlightNodeIds([]);
    setHighlightEdgeIds([]);
    setPathFrom(undefined);
    setPathTo(undefined);
  };

  if (overviewQuery.isLoading) return <LoadingBlock rows={8} />;
  if (overviewQuery.error) return <ErrorState error={overviewQuery.error} onRetry={() => void overviewQuery.refetch()} />;

  return (
    <div>
      <PageHeader
        title={`知识图谱${kb ? ` · ${kb.name}` : ''}`}
        description="关系图初始加载已通过的实体与关系；支持搜索定位、类型过滤、只看邻居、N 跳扩展与路径高亮；选中节点只更新样式，不重置布局。"
        breadcrumb={[{ title: '知识空间', to: '/kbs' }, { title: kb?.name || kbId, to: `/kbs/${kbId}/documents` }, { title: '知识图谱' }]}
        extra={
          <>
            <Select
              style={{ width: 220 }}
              allowClear
              showSearch
              placeholder="路径起点"
              value={pathFrom}
              options={entityOptions}
              onChange={setPathFrom}
              optionFilterProp="label"
            />
            <Button
              icon={<SwapOutlined />}
              aria-label="交换起终点"
              onClick={() => {
                setPathFrom(pathTo);
                setPathTo(pathFrom);
              }}
            />
            <Select
              style={{ width: 220 }}
              allowClear
              showSearch
              placeholder="路径终点"
              value={pathTo}
              options={entityOptions}
              onChange={setPathTo}
              optionFilterProp="label"
            />
            <Button
              icon={<NodeIndexOutlined />}
              disabled={!pathFrom || !pathTo}
              loading={pathMutation.isPending}
              onClick={() => pathMutation.mutate()}
            >
              查询路径
            </Button>
            <Button icon={<ReloadOutlined />} onClick={refreshAll}>
              刷新图谱
            </Button>
          </>
        }
      />

      <Tabs
        activeKey={activeTab}
        onChange={setActiveTab}
        items={[
          {
            key: 'graph',
            label: '关系图与实体',
            children: (
              <>
                <Alert
                  type="info"
                  showIcon
                  style={{ marginBottom: 12 }}
                  message="图视图说明"
                  description="初始图同时加载实体与已通过审核的关系；点击节点只更新选中样式（不重排/不重置视口），点击画布空白取消选择；路径查询与扩展会高亮相关节点与边；完整关系、来源 chunk 与合并回滚见“关系列表”页签。"
                />

                {overview?.truncated ? (
                  <Alert
                    type="warning"
                    showIcon
                    style={{ marginBottom: 12 }}
                    message={`图谱数据量较大：当前加载 ${overview.nodes.length}/${overview.totalEntities} 个实体、${overview.edges.length}/${overview.totalRelations} 条关系`}
                    description="实体按关系度优先截取；可提高加载上限以查看更多（节点过多时会降低画布可读性）。"
                  />
                ) : null}

                <Row gutter={[12, 12]}>
                  <Col span={17}>
                    <Card
                      size="small"
                      title={`关系图（可见节点 ${visibleNodes.length} / 关系 ${visibleEdges.length}）`}
                      extra={
                        selectedEntity ? (
                          <Space wrap>
                            <span>已选：{selectedEntity.label}</span>
                            <Select
                              size="small"
                              style={{ width: 96 }}
                              value={hops}
                              options={Array.from({ length: maxHops }, (_, i) => ({ value: i + 1, label: `${i + 1} 跳` }))}
                              onChange={setHops}
                              aria-label="扩展跳数"
                            />
                            <Button
                              size="small"
                              type="primary"
                              icon={<ExpandOutlined />}
                              loading={expandMutation.isPending}
                              onClick={() => expandMutation.mutate({ id: selectedEntity.id, hops })}
                              data-testid="graph-expand"
                            >
                              扩展
                            </Button>
                            <Button size="small" onClick={() => setSelectedId(null)}>
                              清除选择
                            </Button>
                          </Space>
                        ) : null
                      }
                    >
                      <Space wrap size={12} style={{ marginBottom: 8 }}>
                        <Select
                          style={{ width: 260 }}
                          showSearch
                          allowClear
                          placeholder="搜索并定位实体（名称 / 类型）"
                          options={entityOptions}
                          optionFilterProp="label"
                          value={null}
                          onChange={(id) => {
                            if (id) selectEntity(id, true);
                          }}
                          aria-label="搜索并定位实体"
                        />
                        <Checkbox checked={showLabels} onChange={(e) => setShowLabels(e.target.checked)}>
                          显示标签
                        </Checkbox>
                        <Checkbox checked={focusOnly} disabled={!selectedId} onChange={(e) => setFocusOnly(e.target.checked)}>
                          只看选中及邻居
                        </Checkbox>
                        <Button size="small" onClick={() => setResetSignal((n) => n + 1)}>
                          重置视图
                        </Button>
                        <Button size="small" onClick={resetGraph}>
                          重置画布
                        </Button>
                        <Select
                          size="small"
                          style={{ width: 150 }}
                          value={maxNodes}
                          onChange={(v) => {
                            setMaxNodes(v);
                            setSelectedId(null);
                            setHighlightNodeIds([]);
                            setHighlightEdgeIds([]);
                          }}
                          options={[
                            { value: 100, label: '最多加载 100 实体' },
                            { value: 300, label: '最多加载 300 实体' },
                            { value: 600, label: '最多加载 600 实体' },
                            { value: 1000, label: '最多加载 1000 实体' },
                          ]}
                          aria-label="最大加载实体数"
                        />
                      </Space>
                      <GraphCanvas
                        nodes={visibleNodes}
                        edges={visibleEdges}
                        colorOf={(type) => typeColorMap[type] || '#64748b'}
                        selectedId={selectedId}
                        highlightNodeIds={highlightNodeIds}
                        highlightEdgeIds={highlightEdgeIds}
                        focusRequest={focusRequest}
                        resetSignal={resetSignal}
                        showLabels={showLabels}
                        onNodeClick={(id) => selectEntity(id, false)}
                        onCanvasClick={() => setSelectedId(null)}
                        height={540}
                      />
                      {visibleNodes.length === 0 ? (
                        <Typography.Paragraph type="secondary" style={{ marginTop: 8 }}>
                          当前筛选条件下没有可显示的节点。
                        </Typography.Paragraph>
                      ) : null}
                      {pathResult ? (
                        <Alert
                          style={{ marginTop: 8 }}
                          type={pathResult.found ? 'success' : 'info'}
                          showIcon
                          message={
                            pathResult.found
                              ? `路径查询成功：共 ${pathResult.hops} 跳（${pathResult.names.join(' → ')}，已在图中高亮）`
                              : '路径查询：两个实体之间不存在可达路径'
                          }
                          action={
                            <Button size="small" type="link" onClick={clearPath}>
                              清除路径高亮
                            </Button>
                          }
                          onClose={clearPath}
                        />
                      ) : null}
                    </Card>
                  </Col>
                  <Col span={7}>
                    <Card size="small" title="图例与筛选（F-GRAPH-05）" style={{ marginBottom: 12 }}>
                      <Typography.Text strong>节点类型</Typography.Text>
                      <div style={{ marginTop: 6, marginBottom: 10 }}>
                        <Checkbox.Group
                          value={selectedTypes ?? allTypes}
                          onChange={(vals) => setSelectedTypes(vals.map(String))}
                          style={{ display: 'flex', flexDirection: 'column', gap: 4 }}
                        >
                          {allTypes.map((type) => (
                            <Checkbox key={type} value={type}>
                              <span style={{ display: 'inline-block', width: 10, height: 10, borderRadius: 5, background: typeColorMap[type], marginRight: 6 }} />
                              {type}（{Object.values(canvasNodes).filter((n) => n.type === type).length}）
                            </Checkbox>
                          ))}
                        </Checkbox.Group>
                      </div>
                      <Typography.Text strong>关系类型</Typography.Text>
                      <div style={{ marginTop: 6 }}>
                        {allEdgeTypes.length === 0 ? (
                          <Typography.Text type="secondary">尚未加载关系边</Typography.Text>
                        ) : (
                          <Checkbox.Group
                            value={selectedEdgeTypes ?? allEdgeTypes}
                            onChange={(vals) => setSelectedEdgeTypes(vals.map(String))}
                            style={{ display: 'flex', flexDirection: 'column', gap: 4 }}
                          >
                            {allEdgeTypes.map((type) => (
                              <Checkbox key={type} value={type}>
                                {RELATION_TYPE_LABELS[type] || type}（{Object.values(canvasEdges).filter((e) => e.type === type).length}）
                              </Checkbox>
                            ))}
                          </Checkbox.Group>
                        )}
                      </div>
                    </Card>
                    <Card size="small" title="快捷操作">
                      <Space direction="vertical" size={6} style={{ width: '100%' }}>
                        <Button block onClick={() => setActiveTab('relations')}>
                          查看关系列表与来源 chunk
                        </Button>
                        <Button block onClick={() => setActiveTab('quality')}>
                          质量评估与人工标注
                        </Button>
                        {selectedEntity ? (
                          <Button
                            block
                            onClick={() => {
                              setFocusOnly(true);
                              focusSeq.current += 1;
                              setFocusRequest({ id: selectedEntity.id, seq: focusSeq.current });
                            }}
                          >
                            聚焦选中节点及邻居
                          </Button>
                        ) : null}
                      </Space>
                    </Card>
                  </Col>

                  <Col span={24}>
                    <Card
                      size="small"
                      title={`实体列表（已加载 ${entities.length} / 共 ${overview?.totalEntities ?? entities.length}）`}
                    >
                      <Table
                        size="small"
                        rowKey="id"
                        dataSource={entities}
                        pagination={{ pageSize: 10, showSizeChanger: true, showTotal: (t) => `共 ${t} 个实体` }}
                        scroll={{ x: 900 }}
                        onRow={(record) => ({
                          onClick: () => selectEntity(record.id, true),
                          style: { cursor: 'pointer' },
                        })}
                        columns={[
                          {
                            title: '实体',
                            dataIndex: 'canonicalName',
                            width: 240,
                            render: (v: string, r) => (
                              <Space>
                                <span style={{ display: 'inline-block', width: 8, height: 8, borderRadius: 4, background: typeColorMap[r.type || '未分类'] }} />
                                {v}
                              </Space>
                            ),
                          },
                          { title: '类型', dataIndex: 'type', width: 120, render: (v: string | null) => v || '未分类' },
                          { title: '别名', dataIndex: 'aliases', render: (v: string[]) => (v && v.length > 0 ? v.map((a) => <Tag key={a}>{a}</Tag>) : '—') },
                          { title: '关联关系数', dataIndex: 'degree', width: 110, render: (v: number | undefined) => v ?? 0 },
                          {
                            title: '操作',
                            key: 'actions',
                            width: 120,
                            render: (_, r) => (
                              <Space size={2}>
                                <Button
                                  size="small"
                                  type="link"
                                  onClick={(e) => {
                                    e.stopPropagation();
                                    selectEntity(r.id, true);
                                  }}
                                >
                                  定位
                                </Button>
                                <Button
                                  size="small"
                                  type="link"
                                  onClick={(e) => {
                                    e.stopPropagation();
                                    setPathFrom(r.id);
                                  }}
                                >
                                  设为起点
                                </Button>
                              </Space>
                            ),
                          },
                        ]}
                      />
                    </Card>
                  </Col>
                </Row>

                <Drawer
                  open={Boolean(selectedEntity)}
                  onClose={() => setSelectedId(null)}
                  width={620}
                  title={selectedEntity ? `节点详情 · ${selectedEntity.label}` : '节点详情'}
                  extra={
                    selectedEntity ? (
                      <Space wrap>
                        <Button size="small" onClick={() => { setPathFrom(selectedEntity.id); void message.info('已设为路径起点'); }}>
                          设为起点
                        </Button>
                        <Button size="small" onClick={() => { setPathTo(selectedEntity.id); void message.info('已设为路径终点'); }}>
                          设为终点
                        </Button>
                        <Button
                          size="small"
                          onClick={() => {
                            focusSeq.current += 1;
                            setFocusRequest({ id: selectedEntity.id, seq: focusSeq.current });
                          }}
                        >
                          聚焦
                        </Button>
                        <Button
                          size="small"
                          type="primary"
                          icon={<ExpandOutlined />}
                          loading={expandMutation.isPending}
                          onClick={() => expandMutation.mutate({ id: selectedEntity.id, hops })}
                        >
                          扩展 {hops} 跳
                        </Button>
                      </Space>
                    ) : null
                  }
                >
                  {selectedEntity ? (
                    <Space direction="vertical" size={12} style={{ width: '100%' }}>
                      <Descriptions size="small" column={1} bordered>
                        <Descriptions.Item label="实体 ID">
                          <CopyableText text={selectedEntity.id} label="实体 ID" />
                        </Descriptions.Item>
                        <Descriptions.Item label="规范名">{selectedEntity.label}</Descriptions.Item>
                        <Descriptions.Item label="类型">
                          <Tag color={typeColorMap[selectedEntity.type]}>{selectedEntity.type}</Tag>
                        </Descriptions.Item>
                        <Descriptions.Item label="关联关系数">{selectedEntity.degree ?? neighborQuery.data?.neighbors.length ?? '—'}</Descriptions.Item>
                        <Descriptions.Item label="别名">
                          {neighborQuery.data?.entity.aliases?.length ? neighborQuery.data.entity.aliases.map((a) => <Tag key={a}>{a}</Tag>) : '—'}
                        </Descriptions.Item>
                      </Descriptions>

                      <Typography.Title level={5}>关联关系（{relations.length}）</Typography.Title>
                      {neighborQuery.isLoading ? (
                        <Typography.Text>加载中…</Typography.Text>
                      ) : neighborQuery.error ? (
                        <ErrorState error={neighborQuery.error} onRetry={() => void neighborQuery.refetch()} compact />
                      ) : relations.length === 0 ? (
                        <Typography.Text type="secondary">该实体暂无已生效的关系；可点击“扩展 N 跳”从后端加载邻接关系。</Typography.Text>
                      ) : (
                        <Table
                          size="small"
                          rowKey="relationId"
                          pagination={false}
                          dataSource={relations}
                          scroll={{ x: 620 }}
                          columns={[
                            {
                              title: '方向',
                              dataIndex: 'direction',
                              width: 70,
                              render: (v: string) => <Tag color={v === 'OUTGOING' ? 'blue' : 'purple'}>{v === 'OUTGOING' ? '出边' : '入边'}</Tag>,
                            },
                            {
                              title: '关系 / 邻居',
                              key: 'rel',
                              render: (_, r) => (
                                <span>
                                  <Tag>{edgeLabel(r.type)}</Tag>
                                  {r.direction === 'OUTGOING' ? '→ ' : '← '}
                                  {r.neighbor?.canonicalName || (r.direction === 'OUTGOING' ? r.targetId : r.sourceId)}
                                </span>
                              ),
                            },
                            { title: '置信度', dataIndex: 'confidence', width: 90, render: (v: number) => formatRate(v) },
                            {
                              title: '操作',
                              key: 'actions',
                              width: 110,
                              render: (_, r) => (
                                <Space size={2}>
                                  <Button size="small" type="link" onClick={() => setRelationDetailId(r.relationId)}>
                                    详情
                                  </Button>
                                  {r.neighbor?.id ? (
                                    <Button size="small" type="link" onClick={() => selectEntity(r.neighbor!.id, true)}>
                                      定位
                                    </Button>
                                  ) : null}
                                </Space>
                              ),
                            },
                          ]}
                        />
                      )}
                    </Space>
                  ) : null}
                </Drawer>
              </>
            ),
          },
          { key: 'relations', label: '关系列表', children: <RelationsTab kbId={kbId} onOpenDetail={setRelationDetailId} /> },
          { key: 'quality', label: '质量评估与标注', children: <QualityTab kbId={kbId} onOpenRelation={setRelationDetailId} /> },
        ]}
      />

      <RelationDetailDrawer relationId={relationDetailId} onClose={() => setRelationDetailId(null)} onLocate={locateRelation} />
    </div>
  );
}
