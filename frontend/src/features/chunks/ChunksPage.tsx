import { useEffect, useMemo, useRef, useState } from 'react';
import { Alert, Button, Card, Modal, Pagination, Select, Space, Tag, Tooltip, Typography } from 'antd';
import { ColumnWidthOutlined, DiffOutlined, FileSearchOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useNavigate, useParams, useSearchParams } from 'react-router-dom';
import type { Chunk, DocumentRevision } from '@/api/types';
import { chunksApi } from '@/api/endpoints/chunks';
import { documentsApi } from '@/api/endpoints/documents';
import { kbApi } from '@/api/endpoints/kb';
import { ChunkMetaDrawer } from '@/components/chunk/ChunkMetaDrawer';
import { RawTextView } from '@/components/chunk/RawTextView';
import { DataTable } from '@/components/common/DataTable';
import { EmptyState } from '@/components/common/EmptyState';
import { ErrorState } from '@/components/common/ErrorState';
import { PageHeader } from '@/components/common/PageHeader';
import { formatDateTime } from '@/utils/format';
import { queryKeys } from '@/utils/queryKeys';
import type { ColumnsType } from 'antd/es/table';

function buildRawContext(chunks: Chunk[], target: Chunk): string {
  const ordered = [...chunks].sort((a, b) => a.ordinal - b.ordinal);
  const idx = ordered.findIndex((c) => c.id === target.id);
  const from = Math.max(0, idx - 2);
  const to = Math.min(ordered.length, idx + 3);
  return ordered
    .slice(from, to)
    .map((c) => c.content)
    .join('\n\n');
}

function RevisionCompare({ docId, revisions }: { docId: string; revisions: DocumentRevision[] }) {
  const [leftId, setLeftId] = useState<string | undefined>(revisions[1]?.id ?? revisions[0]?.id);
  const [rightId, setRightId] = useState<string | undefined>(revisions[0]?.id);
  const left = revisions.find((r) => r.id === leftId);
  const right = revisions.find((r) => r.id === rightId);
  const options = revisions.map((r) => ({ value: r.id, label: `v${r.version} · ${r.status} · ${formatDateTime(r.createdAt)}` }));

  const leftChunksQuery = useQuery({
    queryKey: ['revision-chunks', docId, leftId ?? 'none'],
    queryFn: () => documentsApi.chunksByRevision(docId, leftId as string),
    enabled: Boolean(docId) && Boolean(leftId),
  });
  const rightChunksQuery = useQuery({
    queryKey: ['revision-chunks', docId, rightId ?? 'none'],
    queryFn: () => documentsApi.chunksByRevision(docId, rightId as string),
    enabled: Boolean(docId) && Boolean(rightId),
  });
  const leftChunks = leftChunksQuery.data ?? [];
  const rightChunks = rightChunksQuery.data ?? [];
  const chunksReady = leftChunksQuery.data !== undefined && rightChunksQuery.data !== undefined;

  const tokenRange = (chunks: Chunk[]) =>
    chunks.length === 0
      ? '—'
      : `${Math.min(...chunks.map((c) => c.tokenCount))} ~ ${Math.max(...chunks.map((c) => c.tokenCount))}`;
  const strategyVersions = (chunks: Chunk[]) =>
    Array.from(new Set(chunks.map((c) => c.strategyVersion).filter(Boolean))).join(', ') || '—';

  const rows: Array<{ field: string; left: string; right: string; changed: boolean }> = [];
  const add = (field: string, l: string, r: string) => rows.push({ field, left: l, right: r, changed: l !== r });
  if (left && right) {
    add('版本号', `v${left.version}`, `v${right.version}`);
    add('修订状态', left.status, right.status);
    add('解析状态', left.parseStatus || '—', right.parseStatus || '—');
    add('页数', String(left.pageCount ?? '—'), String(right.pageCount ?? '—'));
    add('解析错误', left.parseError || '—', right.parseError || '—');
    add('创建时间', formatDateTime(left.createdAt), formatDateTime(right.createdAt));
    const lMeta = (left.parseMeta || {}) as Record<string, unknown>;
    const rMeta = (right.parseMeta || {}) as Record<string, unknown>;
    add('降级动作', JSON.stringify(lMeta.degradeActions ?? []), JSON.stringify(rMeta.degradeActions ?? []));
    add('缺页页码', JSON.stringify(lMeta.missingPages ?? []), JSON.stringify(rMeta.missingPages ?? []));
    if (chunksReady) {
      add('切片数', String(leftChunks.length), String(rightChunks.length));
      add('Token 范围', tokenRange(leftChunks), tokenRange(rightChunks));
      add('策略版本', strategyVersions(leftChunks), strategyVersions(rightChunks));
      const leftByOrdinal = new Map(leftChunks.map((c) => [c.ordinal, c.content]));
      const rightByOrdinal = new Map(rightChunks.map((c) => [c.ordinal, c.content]));
      const added = Array.from(rightByOrdinal.keys()).filter((o) => !leftByOrdinal.has(o));
      const removed = Array.from(leftByOrdinal.keys()).filter((o) => !rightByOrdinal.has(o));
      const changed = Array.from(rightByOrdinal.keys()).filter((o) => leftByOrdinal.has(o) && leftByOrdinal.get(o) !== rightByOrdinal.get(o));
      rows.push({
        field: '切片差异（基线 → 目标）',
        left: `新增 ${added.length} / 删除 ${removed.length} / 内容变化 ${changed.length}`,
        right: added.length + removed.length + changed.length === 0 ? '两版本切片一致' : '存在差异',
        changed: added.length + removed.length + changed.length > 0,
      });
    } else {
      add('切片对比', '加载中…', '加载中…');
    }
  }

  return (
    <div>
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 12 }}
        message="跨版本对照说明"
        description="通过 GET /api/documents/{id}/revisions/{revisionId}/chunks 读取任意历史版本切片，对比切片数量、Token 范围、策略版本与按序号的内容变化（新增/删除/内容变化）。"
      />
      <Space style={{ marginBottom: 12 }} wrap>
        <Select style={{ width: 320 }} placeholder="基线版本" value={leftId} options={options} onChange={setLeftId} aria-label="基线版本" />
        <Typography.Text>对比</Typography.Text>
        <Select style={{ width: 320 }} placeholder="目标版本" value={rightId} options={options} onChange={setRightId} aria-label="目标版本" />
      </Space>
      {(leftChunksQuery.error || rightChunksQuery.error) ? (
        <Alert type="warning" showIcon style={{ marginBottom: 8 }} message="部分历史版本切片加载失败" description="历史版本切片接口可能不可用；其余元数据对比仍可参考。" />
      ) : null}
      <table style={{ width: '100%', borderCollapse: 'collapse' }}>
        <thead>
          <tr>
            <th style={{ textAlign: 'left', padding: 6, width: 160 }}>字段</th>
            <th style={{ textAlign: 'left', padding: 6 }}>基线</th>
            <th style={{ textAlign: 'left', padding: 6 }}>目标</th>
            <th style={{ textAlign: 'left', padding: 6, width: 80 }}>差异</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((row) => (
            <tr key={row.field} style={{ background: row.changed ? 'rgba(250,173,20,0.12)' : undefined }}>
              <td style={{ padding: 6, borderTop: '1px solid rgba(128,128,128,0.15)' }}>{row.field}</td>
              <td style={{ padding: 6, borderTop: '1px solid rgba(128,128,128,0.15)' }}>{row.left}</td>
              <td style={{ padding: 6, borderTop: '1px solid rgba(128,128,128,0.15)' }}>{row.right}</td>
              <td style={{ padding: 6, borderTop: '1px solid rgba(128,128,128,0.15)' }}>{row.changed ? <Tag color="orange">已变更</Tag> : <Tag>一致</Tag>}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Chunk viewer (F-CHK-01..06). */
export default function ChunksPage() {
  const { kbId = '', docId = '' } = useParams();
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const deepLinkChunkId = searchParams.get('chunk');
  const [strategyVersion, setStrategyVersion] = useState<string | undefined>();
  const [embeddingVersion, setEmbeddingVersion] = useState<string | undefined>();
  const [keyword, setKeyword] = useState('');
  const [page, setPage] = useState(0);
  const [pageSize, setPageSize] = useState(100);
  const [activeChunk, setActiveChunk] = useState<Chunk | null>(null);
  const [rawChunk, setRawChunk] = useState<Chunk | null>(null);
  const [compareOpen, setCompareOpen] = useState(false);

  const { data: docDetail } = useQuery({
    queryKey: queryKeys.document(docId),
    queryFn: () => documentsApi.get(docId),
    enabled: Boolean(docId),
  });
  const { data: kb } = useQuery({ queryKey: queryKeys.kb(kbId), queryFn: () => kbApi.get(kbId), enabled: Boolean(kbId) });
  const { data: revisions } = useQuery({
    queryKey: queryKeys.documentRevisions(docId, { page: 0, size: 50 }),
    queryFn: () => documentsApi.revisions(docId, { page: 0, size: 50 }),
    enabled: Boolean(docId),
  });
  const chunksQuery = useQuery({
    queryKey: queryKeys.chunks(docId, { strategyVersion: strategyVersion ?? '', embeddingVersion: embeddingVersion ?? '' }),
    queryFn: () => documentsApi.chunks(docId),
    enabled: Boolean(docId),
  });
  const chunks = chunksQuery.data ?? [];
  const deepLinkInActive = Boolean(deepLinkChunkId && chunks.some((c) => c.id === deepLinkChunkId));
  const deepLinkFallbackQuery = useQuery({
    queryKey: queryKeys.chunkDetail(deepLinkChunkId || 'none'),
    queryFn: () => chunksApi.get(deepLinkChunkId as string),
    enabled: Boolean(deepLinkChunkId) && chunksQuery.data !== undefined && !deepLinkInActive,
  });
  const rawTextQuery = useQuery({
    queryKey: ['document-raw', docId, rawChunk?.revisionId ?? null, null] as const,
    queryFn: () => documentsApi.rawText(docId, rawChunk?.revisionId),
    enabled: Boolean(docId) && rawChunk !== null,
    staleTime: 60_000,
  });

  // F-CHAT-04 跨页跳转：/chunks?chunk=<chunkId> 打开原文并高亮该分块。
  const handledDeepLink = useRef<string | null>(null);
  useEffect(() => {
    if (!deepLinkChunkId || handledDeepLink.current === deepLinkChunkId) return;
    const target = chunks.find((c) => c.id === deepLinkChunkId) ?? deepLinkFallbackQuery.data?.chunk;
    if (target) {
      handledDeepLink.current = deepLinkChunkId;
      setRawChunk(target);
      setActiveChunk(target);
    }
  }, [deepLinkChunkId, chunks, deepLinkFallbackQuery.data]);

  const strategyOptions = useMemo(
    () => Array.from(new Set(chunks.map((c) => c.strategyVersion).filter((v): v is string => Boolean(v)))).map((v) => ({ value: v, label: v })),
    [chunks],
  );
  const embeddingOptions = useMemo(
    () =>
      Array.from(new Set(chunks.map((c) => (c.embeddingVersion ? `${c.embeddingModel || ''}@${c.embeddingVersion}` : null)).filter((v): v is string => Boolean(v)))).map((v) => ({
        value: v,
        label: v,
      })),
    [chunks],
  );

  const filtered = useMemo(() => {
    const kw = keyword.trim().toLowerCase();
    return chunks
      .filter((c) => (strategyVersion ? c.strategyVersion === strategyVersion : true))
      .filter((c) => (embeddingVersion ? `${c.embeddingModel || ''}@${c.embeddingVersion}` === embeddingVersion : true))
      .filter((c) => (kw ? c.content.toLowerCase().includes(kw) || (c.sectionPath || '').toLowerCase().includes(kw) : true))
      .sort((a, b) => a.ordinal - b.ordinal);
  }, [chunks, strategyVersion, embeddingVersion, keyword]);

  const pageCount = Math.max(1, Math.ceil(filtered.length / pageSize));
  const safePage = Math.min(page, pageCount - 1);
  const paged = filtered.slice(safePage * pageSize, safePage * pageSize + pageSize);

  const columns: ColumnsType<Chunk> = [
    { title: '序号', dataIndex: 'ordinal', key: 'ordinal', width: 64, fixed: 'left' },
    {
      title: '内容摘要',
      dataIndex: 'content',
      key: 'content',
      width: 420,
      render: (text: string) => (
        <Typography.Paragraph style={{ marginBottom: 0, maxWidth: 400 }} ellipsis={{ rows: 2, expandable: true, symbol: '展开' }}>
          {text}
        </Typography.Paragraph>
      ),
    },
    { title: '字数', key: 'chars', width: 70, render: (_, r) => r.content.length },
    { title: 'Tokens', dataIndex: 'tokenCount', key: 'tokenCount', width: 76 },
    {
      title: '章节路径',
      dataIndex: 'sectionPath',
      key: 'sectionPath',
      width: 200,
      render: (v: string | null) => (v ? <Tooltip title={v}><span className="nowrap-ellipsis" style={{ maxWidth: 180 }}>{v}</span></Tooltip> : '—'),
    },
    { title: '页码', dataIndex: 'pageNo', key: 'pageNo', width: 64, render: (v: number | null) => v ?? '—' },
    {
      title: '父块标识',
      dataIndex: 'parentChunkId',
      key: 'parentChunkId',
      width: 120,
      render: (v: string | null) => (v ? <Tag color="blue" title={v}>子块 · {v.slice(0, 6)}</Tag> : <span className="muted">顶层块</span>),
    },
    {
      title: '策略版本',
      dataIndex: 'strategyVersion',
      key: 'strategyVersion',
      width: 190,
      render: (v: string | null) => (v ? <span className="mono">{v}</span> : '—'),
    },
    {
      title: 'Embedding 模型版本',
      key: 'embeddingVersion',
      width: 190,
      render: (_, r) => (r.embeddingVersion ? <span className="mono">{`${r.embeddingModel || ''}@${r.embeddingVersion}`}</span> : '—'),
    },
    {
      title: '操作',
      key: 'actions',
      width: 140,
      fixed: 'right',
      render: (_, r) => (
        <Space size={2}>
          <Button type="link" size="small" onClick={(e) => { e.stopPropagation(); setActiveChunk(r); }}>
            元数据
          </Button>
          <Button type="link" size="small" icon={<FileSearchOutlined />} onClick={(e) => { e.stopPropagation(); setRawChunk(r); }}>
            原文
          </Button>
        </Space>
      ),
    },
  ];

  const doc = docDetail?.document;

  return (
    <div>
      <PageHeader
        title={`切片查看器${doc ? ` · ${doc.title}` : ''}`}
        description="浏览活动版本切片；点击行打开元数据抽屉，支持按策略版本 / Embedding 版本 / 关键字筛选，单页最多 500 条并启用虚拟滚动。"
        breadcrumb={[
          { title: '知识空间', to: '/kbs' },
          { title: kb?.name || kbId, to: `/kbs/${kbId}/documents` },
          { title: doc?.title || '文档', to: `/kbs/${kbId}/documents/${docId}` },
          { title: '切片查看器' },
        ]}
        extra={
          <>
            <Button icon={<DiffOutlined />} onClick={() => setCompareOpen(true)}>
              跨版本对照
            </Button>
            <Button icon={<ColumnWidthOutlined />} onClick={() => navigate(`/kbs/${kbId}/documents/${docId}`)}>
              文档详情
            </Button>
          </>
        }
      />

      <Card size="small" style={{ marginBottom: 12 }}>
        <Space wrap>
          <Select
            allowClear
            placeholder="切分策略版本"
            style={{ width: 240 }}
            value={strategyVersion}
            options={strategyOptions}
            onChange={(v) => { setStrategyVersion(v); setPage(0); }}
            aria-label="按策略版本筛选"
          />
          <Select
            allowClear
            placeholder="Embedding 模型版本"
            style={{ width: 240 }}
            value={embeddingVersion}
            options={embeddingOptions}
            onChange={(v) => { setEmbeddingVersion(v); setPage(0); }}
            aria-label="按 Embedding 版本筛选"
          />
          <input
            aria-label="切片关键字"
            placeholder="按内容或章节关键字筛选"
            value={keyword}
            onChange={(e) => { setKeyword(e.target.value); setPage(0); }}
            style={{ padding: '4px 10px', borderRadius: 6, border: '1px solid rgba(128,128,128,0.35)', background: 'transparent', color: 'inherit', width: 240 }}
          />
          <Typography.Text type="secondary">
            共 {chunks.length} 个切片，筛选后 {filtered.length} 个
          </Typography.Text>
        </Space>
      </Card>

      {chunksQuery.isLoading ? (
        <Typography.Text>加载中…</Typography.Text>
      ) : chunksQuery.error ? (
        <ErrorState error={chunksQuery.error} onRetry={() => void chunksQuery.refetch()} />
      ) : chunks.length === 0 ? (
        <EmptyState
          title="该文档还没有切片"
          description="上传文档后解析完成，需要发起构建（PARSE→CHUNK→…）才会生成切片。"
          action={<Button type="primary" onClick={() => navigate(`/kbs/${kbId}/builds`)}>前往构建</Button>}
        />
      ) : (
        <>
          <DataTable<Chunk>
            tableKey="chunks"
            columns={columns}
            dataSource={paged}
            rowKey="id"
            loading={chunksQuery.isFetching}
            pagination={false}
            scroll={{ x: 1600, y: 540 }}
            onRow={(record) => ({ onClick: () => setActiveChunk(record) })}
          />
          <div style={{ display: 'flex', justifyContent: 'flex-end', marginTop: 12 }}>
            <Pagination
              current={safePage + 1}
              pageSize={pageSize}
              total={filtered.length}
              showSizeChanger
              pageSizeOptions={[100, 200, 500]}
              showTotal={(total) => `共 ${total} 条`}
              onChange={(p, s) => { setPage(p - 1); setPageSize(Math.min(500, s)); }}
            />
          </div>
        </>
      )}

      <ChunkMetaDrawer chunk={activeChunk} onClose={() => setActiveChunk(null)} onLocate={(c) => setRawChunk(c)} />

      <Modal
        title={rawChunk ? `原文片段 · 切片 #${rawChunk.ordinal}（已高亮）` : '原文片段'}
        open={rawChunk !== null}
        onCancel={() => setRawChunk(null)}
        footer={<Button onClick={() => setRawChunk(null)}>关闭</Button>}
        width={820}
        destroyOnHidden
      >
        {rawChunk ? (
          <>
            <Typography.Paragraph type="secondary">
              高亮区域为所选切片在文档原文中的位置（优先来自 GET /api/documents/&#123;id&#125;/raw 的解析原文，失败时回退为相邻切片拼接）。
              版本：v{rawChunk.docVersion ?? '—'} · 章节：{rawChunk.sectionPath || '—'} · 页码：{rawChunk.pageNo ?? '—'}
              {rawTextQuery.data ? ` · 来源：${rawTextQuery.data.source}` : ''}
            </Typography.Paragraph>
            {rawTextQuery.isLoading ? (
              <Typography.Text>加载原文…</Typography.Text>
            ) : rawTextQuery.data ? (
              <RawTextView text={rawTextQuery.data.text || rawChunk.content} highlight={rawChunk.content} maxHeight={480} />
            ) : (
              <RawTextView text={buildRawContext(chunks, rawChunk)} highlight={rawChunk.content} maxHeight={480} />
            )}
          </>
        ) : null}
      </Modal>

      <Modal
        title="跨版本对照"
        open={compareOpen}
        onCancel={() => setCompareOpen(false)}
        footer={<Button onClick={() => setCompareOpen(false)}>关闭</Button>}
        width={900}
        destroyOnHidden
      >
        <RevisionCompare docId={docId} revisions={revisions?.items ?? []} />
      </Modal>
    </div>
  );
}
