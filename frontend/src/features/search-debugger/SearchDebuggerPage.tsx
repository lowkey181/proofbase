import { useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert,
  App,
  Button,
  Card,
  Col,
  Collapse,
  Descriptions,
  Drawer,
  Input,
  InputNumber,
  Row,
  Space,
  Table,
  Tag,
  Tooltip,
  Typography,
} from 'antd';
import { DiffOutlined, SearchOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams, useSearchParams } from 'react-router-dom';
import type { SearchOutcome } from '@/api/types';
import { INTENT_LABELS } from '@/api/dictionaries';
import { kbApi } from '@/api/endpoints/kb';
import { searchApi } from '@/api/endpoints/search';
import { CopyableText } from '@/components/common/CopyableText';
import { EmptyState } from '@/components/common/EmptyState';
import { ErrorState } from '@/components/common/ErrorState';
import { JsonBlock } from '@/components/common/JsonBlock';
import { PageHeader } from '@/components/common/PageHeader';
import { AssembledPreview } from '@/components/retrieval/AssembledPreview';
import { PathCandidates } from '@/components/retrieval/PathCandidates';
import { FusionRankTable, RerankCompare } from '@/components/retrieval/RankViews';
import { TraceTimeline } from '@/components/retrieval/TraceTimeline';
import { useAppStore } from '@/stores/app';
import { formatDuration } from '@/utils/format';
import { queryKeys } from '@/utils/queryKeys';

interface CompareResult {
  topK: number;
  outcome: SearchOutcome;
}

/** Retrieval debugger (F-SRC-01..07). */
export default function SearchDebuggerPage() {
  const { kbId = '' } = useParams();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { message } = App.useApp();
  const [searchParams, setSearchParams] = useSearchParams();
  const recordChunkHits = useAppStore((s) => s.recordChunkHits);
  const initialQ = searchParams.get('q') || '';

  const [queryText, setQueryText] = useState(initialQ);
  const [topK, setTopK] = useState(5);
  const [docIdFilter, setDocIdFilter] = useState('');
  const [tagFilter, setTagFilter] = useState('');
  const [compareA, setCompareA] = useState(5);
  const [compareB, setCompareB] = useState(10);
  const [compareRows, setCompareRows] = useState<CompareResult[] | null>(null);
  const [traceOpen, setTraceOpen] = useState(false);
  const [traceIdForView, setTraceIdForView] = useState<string | null>(null);
  const autoRanFor = useRef<string>('');

  const { data: kb } = useQuery({ queryKey: queryKeys.kb(kbId), queryFn: () => kbApi.get(kbId), enabled: Boolean(kbId) });

  const filters = useMemo(() => {
    const f: Record<string, string | number> = {};
    if (docIdFilter.trim()) f.docId = docIdFilter.trim();
    if (tagFilter.trim()) f.tags = tagFilter.trim();
    return f;
  }, [docIdFilter, tagFilter]);

  const searchMutation = useMutation({
    mutationFn: (payload: { query: string; topK: number; filters: Record<string, unknown> }) =>
      searchApi.search({ kbId, query: payload.query, topK: payload.topK, filters: Object.keys(payload.filters).length > 0 ? payload.filters : undefined }),
    onSuccess: (outcome) => {
      recordChunkHits(outcome.candidates.map((c) => c.chunkId));
      void queryClient.setQueryData(queryKeys.trace(outcome.traceId), undefined);
    },
    onError: (err: Error) => void message.error(err.message || '检索失败'),
  });

  const runSearch = (text?: string, k?: number) => {
    const q = (text ?? queryText).trim();
    if (!q) {
      void message.warning('请输入查询内容');
      return;
    }
    searchMutation.mutate({ query: q, topK: k ?? topK, filters });
  };

  // 全局搜索 / 深链：?q=... 直接触发一次搜索。
  useEffect(() => {
    if (initialQ && autoRanFor.current !== `${initialQ}|${topK}`) {
      autoRanFor.current = `${initialQ}|${topK}`;
      setQueryText(initialQ);
      searchMutation.mutate({ query: initialQ, topK, filters });
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [initialQ]);

  // F-SRC-01：参数变化时重新查询（后端单次请求只接受 topK）。
  const onTopKChange = (value: number) => {
    setTopK(value);
    if (queryText.trim() && searchMutation.data) {
      searchMutation.mutate({ query: queryText.trim(), topK: value, filters });
    }
  };

  const outcome = searchMutation.data;
  const rewriteStage = outcome?.stages.find((s) => s.stage === 'rewrite');
  const rerankStage = outcome?.stages.find((s) => s.stage === 'rerank');
  const compareMutation = useMutation({
    mutationFn: async () => {
      const q = queryText.trim();
      if (!q) throw new Error('请先输入查询');
      const [a, b] = await Promise.all([
        searchApi.search({ kbId, query: q, topK: compareA, filters: Object.keys(filters).length > 0 ? filters : undefined }),
        searchApi.search({ kbId, query: q, topK: compareB, filters: Object.keys(filters).length > 0 ? filters : undefined }),
      ]);
      return [
        { topK: compareA, outcome: a },
        { topK: compareB, outcome: b },
      ] as CompareResult[];
    },
    onSuccess: (rows) => {
      setCompareRows(rows);
      recordChunkHits(rows.flatMap((r) => r.outcome.candidates.map((c) => c.chunkId)));
    },
    onError: (err: Error) => void message.error(err.message || '对比运行失败'),
  });

  const traceQuery = useQuery({
    queryKey: queryKeys.trace(traceIdForView || 'none'),
    queryFn: () => searchApi.trace(traceIdForView as string),
    enabled: Boolean(traceIdForView) && traceOpen,
  });
  const promptQuery = useQuery({
    queryKey: ['trace-prompt', traceIdForView, null, null] as const,
    queryFn: () => searchApi.tracePrompt(traceIdForView as string),
    enabled: Boolean(traceIdForView) && traceOpen,
  });

  const traceStats = useMemo(() => {
    if (!outcome) return null;
    const degradedPaths = outcome.failedPaths || [];
    return { degradedPaths };
  }, [outcome]);

  return (
    <div>
      <PageHeader
        title={`检索调试台${kb ? ` · ${kb.name}` : ''}`}
        description="展示三路召回候选、RRF 融合名次、精排前后变化、上下文组装与 Trace 时间线；接口：POST /api/search。"
        breadcrumb={[{ title: '知识空间', to: '/kbs' }, { title: kb?.name || kbId, to: `/kbs/${kbId}/documents` }, { title: '检索调试台' }]}
      />

      <Card size="small" style={{ marginBottom: 12 }}>
        <Space.Compact style={{ width: '100%' }}>
          <Input
            size="large"
            value={queryText}
            onChange={(e) => setQueryText(e.target.value)}
            onPressEnter={() => {
              const next = new URLSearchParams(searchParams);
              if (queryText.trim()) next.set('q', queryText.trim());
              else next.delete('q');
              setSearchParams(next, { replace: true });
              autoRanFor.current = `${queryText.trim()}|${topK}`;
              runSearch();
            }}
            placeholder="输入查询，例如：一线城市出差住宿费每晚限额是多少？或错误码 INGEST_EMPTY_FILE"
            aria-label="检索查询"
            data-testid="search-input"
          />
          <Button
            type="primary"
            size="large"
            icon={<SearchOutlined />}
            loading={searchMutation.isPending}
            onClick={() => runSearch()}
            data-testid="search-submit"
          >
            检索
          </Button>
        </Space.Compact>

        <Row gutter={[12, 8]} style={{ marginTop: 12 }}>
          <Col span={4}>
            <Typography.Text type="secondary">最终返回 Top-K（可调，变更即重检）</Typography.Text>
            <InputNumber min={1} max={50} value={topK} onChange={(v) => onTopKChange(v ?? 5)} style={{ width: '100%' }} data-testid="topk-input" />
          </Col>
          <Col span={5}>
            <Typography.Text type="secondary">过滤：文档 ID（docId）</Typography.Text>
            <Input
              value={docIdFilter}
              onChange={(e) => setDocIdFilter(e.target.value)}
              onPressEnter={() => runSearch()}
              placeholder="可选，精确匹配，回车重检"
              allowClear
            />
          </Col>
          <Col span={4}>
            <Typography.Text type="secondary">过滤：标签（tags）</Typography.Text>
            <Input
              value={tagFilter}
              onChange={(e) => setTagFilter(e.target.value)}
              onPressEnter={() => runSearch()}
              placeholder="可选，回车重检"
              allowClear
            />
          </Col>
          <Col span={3}>
            <Typography.Text type="secondary">&nbsp;</Typography.Text>
            <Button block icon={<SearchOutlined />} loading={searchMutation.isPending} onClick={() => runSearch()}>
              应用过滤重检
            </Button>
          </Col>
          <Col span={8}>
            <Typography.Text type="secondary">后端固定参数与本次运行实际阶段（/api/search 仅接受 kbId/query/filters/topK）</Typography.Text>
            <Space wrap size={6}>
              <Tooltip title="kb.retrieval.bm25-top-k 默认 50">
                <Tag>BM25 TopK 50（只读）</Tag>
              </Tooltip>
              <Tag>Dense TopK 50（只读）</Tag>
              <Tag>Graph TopK 20（只读）</Tag>
              <Tag>RRF k=60（只读）</Tag>
              <Tag>精排 Top-N 50（只读）</Tag>
              <Tag>图谱跳数上限 3（只读）</Tag>
              {outcome ? (
                <>
                  <Tag color={rewriteStage?.rewritten ? 'green' : 'default'}>
                    改写：{rewriteStage?.rewritten ? '已开启' : '未触发'}
                    {rewriteStage?.hyde ? '（HyDE）' : ''}
                  </Tag>
                  <Tag color={rerankStage?.degraded ? 'red' : 'green'}>
                    精排：{rerankStage?.degraded ? '降级' : '开启'}
                    {typeof rerankStage?.outputCount === 'number' ? `（输出 ${rerankStage.outputCount}）` : ''}
                  </Tag>
                </>
              ) : (
                <>
                  <Tag>改写：由后端配置决定（发起检索后展示实际阶段）</Tag>
                  <Tag>精排：由后端配置决定（发起检索后展示实际阶段）</Tag>
                </>
              )}
            </Space>
          </Col>
        </Row>
      </Card>

      {searchMutation.error ? <ErrorState error={searchMutation.error} title="检索失败" onRetry={() => runSearch()} /> : null}

      {outcome ? (
        <>
          <Card size="small" style={{ marginBottom: 12 }}>
            <Space wrap size={12}>
              <Tag color="blue">意图：{INTENT_LABELS[outcome.intent] || outcome.intent}</Tag>
              {outcome.exactMatch ? <Tag color="gold">精确匹配</Tag> : null}
              {outcome.degraded ? <Tag color="red">降级（失败路径：{(outcome.failedPaths || []).join(', ') || '未知'}）</Tag> : <Tag color="green">三路正常</Tag>}
              {outcome.cached ? <Tag>命中缓存</Tag> : null}
              <Typography.Text>检索耗时：{formatDuration(outcome.retrievalLatencyMs)}</Typography.Text>
              <Typography.Text>上下文 Token：{outcome.totalTokens}</Typography.Text>
              <Typography.Text>
                traceId：<CopyableText text={outcome.traceId} label=" traceId" />
              </Typography.Text>
              <Button size="small" onClick={() => { setTraceIdForView(outcome.traceId); setTraceOpen(true); }}>
                回放 Trace / Prompt
              </Button>
            </Space>
            {traceStats && traceStats.degradedPaths.length > 0 ? (
              <Alert
                type="warning"
                showIcon
                style={{ marginTop: 8 }}
                message={`召回降级：${traceStats.degradedPaths.join('、')} 路失败，其余路径继续返回结果`}
                description="对应阶段在下方 Trace 时间线中以红色“降级”标注；后端错误域 RETRIEVAL 的参数问题会在此处提示。"
              />
            ) : null}
          </Card>

          <Card size="small" title="三路召回候选（F-SRC-02）" className="section-gap">
            <PathCandidates candidates={outcome.candidates} stages={outcome.stages} />
          </Card>

          <Card size="small" title="融合名次对比（F-SRC-03）" className="section-gap">
            <FusionRankTable candidates={outcome.candidates} />
          </Card>

          <Card size="small" title="精排前后对比（F-SRC-04）" className="section-gap">
            <RerankCompare candidates={outcome.candidates} stages={outcome.stages} />
          </Card>

          <Card size="small" title="上下文组装预览（F-SRC-05）" className="section-gap">
            <AssembledPreview assembled={outcome.assembled} dropped={outcome.dropped} totalTokens={outcome.totalTokens} />
          </Card>

          <Card size="small" title="Trace 时间线（F-SRC-06）" className="section-gap">
            <TraceTimeline stages={outcome.stages} totalMs={outcome.retrievalLatencyMs} />
          </Card>
        </>
      ) : !searchMutation.isPending ? (
        <Card size="small">
          <EmptyState
            title="输入查询开始调试"
            description="支持输入自然语言问题、错误码（如 INGEST_EMPTY_FILE）或数字编号；回车或点击检索。"
            action={<Button type="primary" icon={<SearchOutlined />} onClick={() => runSearch()}>检索</Button>}
          />
        </Card>
      ) : null}

      <Card
        size="small"
        title="对比运行（Top-K 差异对比，F-SRC-07 适配）"
        className="section-gap"
        extra={<Typography.Text type="secondary">同一查询、两组 Top-K 各跑一次，比较候选数/耗时/Top-1/重叠度；Recall@K、Hit Rate@K 等指标对比见评测中心</Typography.Text>}
      >
        <Space wrap>
          <span>配置 A Top-K</span>
          <InputNumber min={1} max={50} value={compareA} onChange={(v) => setCompareA(v ?? 5)} />
          <span>配置 B Top-K</span>
          <InputNumber min={1} max={50} value={compareB} onChange={(v) => setCompareB(v ?? 10)} />
          <Button icon={<DiffOutlined />} loading={compareMutation.isPending} disabled={!queryText.trim()} onClick={() => compareMutation.mutate()} data-testid="compare-run-button">
            对比运行
          </Button>
          <Button type="link" onClick={() => navigate(`/kbs/${kbId}/evaluation`)}>
            前往评测中心查看 Recall@K / Hit Rate@K 对比
          </Button>
        </Space>
        {compareRows ? (
          <Table
            style={{ marginTop: 12 }}
            size="small"
            rowKey="topK"
            pagination={false}
            dataSource={compareRows}
            columns={[
              { title: '配置', key: 'cfg', width: 80, render: (_, __, index) => (index === 0 ? 'A' : 'B') },
              { title: 'Top-K', dataIndex: 'topK', width: 80 },
              { title: '返回候选数', key: 'count', width: 100, render: (_, r) => r.outcome.candidates.length },
              { title: '检索耗时', key: 'latency', width: 110, render: (_, r) => formatDuration(r.outcome.retrievalLatencyMs) },
              { title: 'Top-1 切片', key: 'top1', width: 220, render: (_, r) => <span className="mono" style={{ fontSize: 11 }}>{r.outcome.candidates[0]?.chunkId.slice(0, 12) ?? '—'}</span> },
              {
                title: '与另一组 Top-K 重叠',
                key: 'overlap',
                render: (_, r, index) => {
                  const other = compareRows[1 - index];
                  const ids = new Set(r.outcome.candidates.map((c) => c.chunkId));
                  const otherIds = new Set(other.outcome.candidates.map((c) => c.chunkId));
                  const overlap = Array.from(ids).filter((id) => otherIds.has(id)).length;
                  return `${overlap} / ${ids.size}`;
                },
              },
              { title: '降级', key: 'degraded', render: (_, r) => (r.outcome.degraded ? <Tag color="red">是</Tag> : <Tag color="green">否</Tag>) },
            ]}
          />
        ) : null}
      </Card>

      <Drawer
        open={traceOpen}
        onClose={() => setTraceOpen(false)}
        width={720}
        title={traceIdForView ? `Trace 回放 · ${traceIdForView}` : 'Trace 回放'}
      >
        {traceQuery.isLoading ? (
          <Typography.Text>加载中…</Typography.Text>
        ) : traceQuery.error ? (
          <ErrorState error={traceQuery.error} onRetry={() => void traceQuery.refetch()} />
        ) : traceQuery.data ? (
          <Space direction="vertical" size={12} style={{ width: '100%' }}>
            <Descriptions size="small" column={2} bordered>
              <Descriptions.Item label="查询" span={2}>{traceQuery.data.query}</Descriptions.Item>
              <Descriptions.Item label="意图">{traceQuery.data.intent}</Descriptions.Item>
              <Descriptions.Item label="操作人">{traceQuery.data.actorId}</Descriptions.Item>
              <Descriptions.Item label="检索耗时">{formatDuration(traceQuery.data.latencyMs)}</Descriptions.Item>
              <Descriptions.Item label="首字节耗时">{formatDuration(traceQuery.data.firstTokenMs)}</Descriptions.Item>
              <Descriptions.Item label="降级">{traceQuery.data.degraded ? '是' : '否'}</Descriptions.Item>
              <Descriptions.Item label="精确匹配">{traceQuery.data.exactMatch ? '是' : '否'}</Descriptions.Item>
              <Descriptions.Item label="模型" span={2}>{traceQuery.data.modelNames?.join(', ') || '—'}</Descriptions.Item>
            </Descriptions>
            <Collapse
              defaultActiveKey={['prompt']}
              items={[
                {
                  key: 'prompt',
                  label: 'Prompt（system / user）',
                  children: promptQuery.data ? (
                    <Space direction="vertical" style={{ width: '100%' }}>
                      <Typography.Text strong>system</Typography.Text>
                      <JsonBlock value={promptQuery.data.system ?? ''} maxHeight={200} />
                      <Typography.Text strong>user</Typography.Text>
                      <JsonBlock value={promptQuery.data.user ?? ''} maxHeight={320} />
                    </Space>
                  ) : (
                    <Typography.Text type="secondary">暂无 Prompt（检索类请求不生成 Prompt）</Typography.Text>
                  ),
                },
                { key: 'stages', label: 'stages 与上下文', children: <JsonBlock value={traceQuery.data.stages ?? {}} maxHeight={320} /> },
                { key: 'answer', label: '回答与引用', children: <JsonBlock value={traceQuery.data.answer ?? {}} maxHeight={260} /> },
                { key: 'raw', label: '完整 Trace', children: <JsonBlock value={traceQuery.data} maxHeight={320} /> },
              ]}
            />
          </Space>
        ) : null}
      </Drawer>
    </div>
  );
}
