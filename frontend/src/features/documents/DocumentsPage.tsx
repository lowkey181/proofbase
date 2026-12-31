import { useEffect, useMemo, useState } from 'react';
import { App, Button, Input, Modal, Select, Space, Tag, Typography } from 'antd';
import {
  DeleteOutlined,
  PlusOutlined,
  SyncOutlined,
  TagsOutlined,
  TeamOutlined,
} from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams } from 'react-router-dom';
import type { AclEntry, DocumentSummary } from '@/api/types';
import { kbApi } from '@/api/endpoints/kb';
import { documentsApi } from '@/api/endpoints/documents';
import { AclEditor, normalizeAcl, validateAcl } from '@/components/common/AclEditor';
import { DataTable } from '@/components/common/DataTable';
import { EmptyState } from '@/components/common/EmptyState';
import { ErrorState } from '@/components/common/ErrorState';
import { PageHeader } from '@/components/common/PageHeader';
import { StatusTag, type StatusColor } from '@/components/common/StatusTag';
import { usePermission } from '@/hooks/usePermission';
import { useAppStore } from '@/stores/app';
import { formatDateTime } from '@/utils/format';
import { queryKeys } from '@/utils/queryKeys';
import type { ColumnsType } from 'antd/es/table';
import { UploadModal } from './UploadModal';

const STATUS_FILTER_OPTIONS = [
  { value: 'ALL', label: '全部状态' },
  { value: 'READY', label: '已就绪' },
  { value: 'PARSED', label: '已解析（待构建）' },
  { value: 'PARSING', label: '解析中' },
  { value: 'PARSE_FAILED', label: '解析失败' },
  { value: 'NONE', label: '未解析' },
];

const STATUS_META: Record<string, { label: string; color: StatusColor }> = {
  READY: { label: '已就绪', color: 'success' },
  PARSED: { label: '已解析（待构建）', color: 'processing' },
  PARSING: { label: '解析中', color: 'processing' },
  PARSE_FAILED: { label: '解析失败', color: 'error' },
  NONE: { label: '未解析', color: 'default' },
};

function statusMeta(key: string) {
  return STATUS_META[key] ?? { label: key || '未知', color: 'default' as StatusColor };
}

/** Document list page (F-DOC-01..07): server-side filtering/sorting with one summary request per page. */
export default function DocumentsPage() {
  const { kbId = '' } = useParams();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { message, modal } = App.useApp();
  const canWrite = usePermission('doc:write');
  const addRecentBuild = useAppStore((s) => s.addRecentBuild);

  const [page, setPage] = useState(0);
  const [size, setSize] = useState(10);
  const [keywordInput, setKeywordInput] = useState('');
  const [keyword, setKeyword] = useState('');
  const [statusFilter, setStatusFilter] = useState('ALL');
  const [tagFilter, setTagFilter] = useState('');
  const [sortField, setSortField] = useState<'updatedAt' | 'createdAt' | 'title'>('updatedAt');
  const [sortOrder, setSortOrder] = useState<'desc' | 'asc'>('desc');
  const [uploadOpen, setUploadOpen] = useState(false);
  const [selectedKeys, setSelectedKeys] = useState<React.Key[]>([]);
  const [tagTarget, setTagTarget] = useState<DocumentSummary | null>(null);
  const [tagDraft, setTagDraft] = useState('');
  const [aclTarget, setAclTarget] = useState<DocumentSummary | null>(null);
  const [aclDraft, setAclDraft] = useState<AclEntry[]>([]);

  // 对关键字做防抖，避免每敲一个字就发一次请求。
  useEffect(() => {
    const timer = setTimeout(() => {
      setKeyword(keywordInput.trim());
      setPage(0);
    }, 300);
    return () => clearTimeout(timer);
  }, [keywordInput]);

  const filters = {
    q: keyword,
    status: statusFilter === 'ALL' ? '' : statusFilter,
    tag: tagFilter.trim(),
    sort: sortField,
    order: sortOrder,
  };

  const { data: kb } = useQuery({
    queryKey: queryKeys.kb(kbId),
    queryFn: () => kbApi.get(kbId),
    enabled: Boolean(kbId),
  });

  const { data, isLoading, error, refetch, isFetching } = useQuery({
    queryKey: queryKeys.documents(kbId, filters, { page, size }),
    queryFn: () =>
      kbApi.documentSummaries(kbId, {
        page,
        size,
        q: keyword || undefined,
        status: statusFilter === 'ALL' ? undefined : statusFilter,
        tag: tagFilter.trim() || undefined,
        sort: sortField,
        order: sortOrder,
      }),
    enabled: Boolean(kbId),
  });
  const rows = useMemo(() => data?.items ?? [], [data]);

  const invalidateDocs = () => {
    void queryClient.invalidateQueries({ queryKey: ['documents', kbId] });
    void queryClient.invalidateQueries({ queryKey: ['document'] });
    void queryClient.invalidateQueries({ queryKey: ['document-chunk-count'] });
    void queryClient.invalidateQueries({ queryKey: ['kb-document-counts'] });
    void queryClient.invalidateQueries({ queryKey: ['kb-doc-counts'] });
  };

  const deleteMutation = useMutation({
    mutationFn: async (ids: string[]) => {
      for (const id of ids) {
        await documentsApi.remove(id);
      }
      return ids.length;
    },
    onSuccess: (count) => {
      void message.success(`已软删除 ${count} 篇文档，切片与索引将异步清理`);
      setSelectedKeys([]);
      invalidateDocs();
    },
    onError: (err: Error) => void message.error(err.message || '删除失败'),
  });

  const rebuildMutation = useMutation({
    mutationFn: (doc: DocumentSummary) => documentsApi.rebuild(doc.id),
    onSuccess: (res) => {
      void message.success('已触发重建，正在跳转构建进度页');
      addRecentBuild({ taskId: res.buildTaskId, kbId, snapshotId: null, createdAt: new Date().toISOString() });
      navigate(`/kbs/${kbId}/builds?task=${res.buildTaskId}`);
    },
    onError: (err: Error & { code?: string }) => {
      if (err.code === 'BUILD_LOCKED') void message.warning('该知识空间已有构建进行中，请稍后再试');
      else void message.error(err.message || '重建失败');
    },
  });

  const tagMutation = useMutation({
    mutationFn: async (payload: { doc: DocumentSummary; tags: string[] }) => documentsApi.update(payload.doc.id, { tags: payload.tags }),
    onSuccess: () => {
      void message.success('标签已更新');
      setTagTarget(null);
      invalidateDocs();
    },
    onError: (err: Error) => void message.error(err.message || '更新失败'),
  });

  const aclMutation = useMutation({
    mutationFn: async (payload: { doc: DocumentSummary; acl: AclEntry[] }) => documentsApi.update(payload.doc.id, { acl: payload.acl }),
    onSuccess: () => {
      void message.success('文档权限已更新（后端异步同步到切片与索引）');
      setAclTarget(null);
      invalidateDocs();
    },
    onError: (err: Error) => void message.error(err.message || '权限更新失败'),
  });

  const confirmDelete = (targets: DocumentSummary[]) => {
    if (targets.length === 0) return;
    modal.confirm({
      title: `确认删除 ${targets.length} 篇文档？`,
      width: 540,
      content: (
        <div>
          <Typography.Paragraph>
            将软删除以下文档，并从向量索引、倒排索引与图谱中异步清理对应切片；审计日志会记录 DELETE 事件。
          </Typography.Paragraph>
          <ul style={{ maxHeight: 160, overflow: 'auto', paddingLeft: 18 }}>
            {targets.slice(0, 10).map((d) => (
              <li key={d.id}>{d.title}</li>
            ))}
            {targets.length > 10 ? <li>… 其余 {targets.length - 10} 篇</li> : null}
          </ul>
        </div>
      ),
      okText: `确认删除 ${targets.length} 篇`,
      okButtonProps: { danger: true },
      onOk: async () => {
        await deleteMutation.mutateAsync(targets.map((t) => t.id));
      },
    });
  };

  const columns: ColumnsType<DocumentSummary> = [
    {
      title: '标题',
      dataIndex: 'title',
      key: 'title',
      width: 260,
      fixed: 'left',
      render: (_, row) => (
        <Space direction="vertical" size={0}>
          <Typography.Link onClick={() => navigate(`/kbs/${kbId}/documents/${row.id}`)}>
            <span className="nowrap-ellipsis" style={{ maxWidth: 240 }} title={row.title}>
              {row.title}
            </span>
          </Typography.Link>
          <Typography.Text type="secondary" className="mono" style={{ fontSize: 11 }}>
            {row.sourceName || row.id}
          </Typography.Text>
        </Space>
      ),
    },
    {
      title: '标签',
      dataIndex: 'tags',
      key: 'tags',
      width: 160,
      render: (tags: string[]) =>
        tags && tags.length > 0 ? (
          <Space size={2} wrap>
            {tags.slice(0, 3).map((t) => (
              <Tag key={t} style={{ marginInlineEnd: 2 }}>
                {t}
              </Tag>
            ))}
            {tags.length > 3 ? <Tag>+{tags.length - 3}</Tag> : null}
          </Space>
        ) : (
          <span className="muted">—</span>
        ),
    },
    {
      title: '解析状态',
      dataIndex: 'parseStatus',
      key: 'parseStatus',
      width: 150,
      render: (v: string, row) => {
        const meta = statusMeta(v);
        return <StatusTag status={meta.label} colorMap={{ [meta.label]: meta.color }} tooltip={row.parseError || undefined} />;
      },
    },
    { title: '类型', dataIndex: 'fileType', key: 'fileType', width: 80 },
    { title: '页数', dataIndex: 'pageCount', key: 'pageCount', width: 70, render: (v: number | null | undefined) => (v === null || v === undefined ? '—' : v) },
    { title: '切片数', dataIndex: 'chunkCount', key: 'chunkCount', width: 80, render: (v: number | undefined) => (v === undefined ? '—' : v) },
    {
      title: '最新版本',
      dataIndex: 'revisionVersion',
      key: 'revisionVersion',
      width: 90,
      render: (v: number | null | undefined) => (v === null || v === undefined ? '—' : `v${v}`),
    },
    { title: '更新时间', dataIndex: 'updatedAt', key: 'updatedAt', width: 170, render: (v: string) => formatDateTime(v) },
    {
      title: '操作',
      key: 'actions',
      width: 260,
      fixed: 'right',
      render: (_, row) => (
        <Space size={2} wrap>
          <Button type="link" size="small" onClick={() => navigate(`/kbs/${kbId}/documents/${row.id}`)}>
            详情
          </Button>
          <Button type="link" size="small" onClick={() => navigate(`/kbs/${kbId}/documents/${row.id}/chunks`)}>
            切片
          </Button>
          {canWrite ? (
            <>
              <Button
                type="link"
                size="small"
                icon={<SyncOutlined />}
                loading={rebuildMutation.isPending && rebuildMutation.variables?.id === row.id}
                onClick={() => rebuildMutation.mutate(row)}
              >
                重建
              </Button>
              <Button
                type="link"
                size="small"
                icon={<TagsOutlined />}
                onClick={() => {
                  setTagTarget(row);
                  setTagDraft((row.tags || []).join(', '));
                }}
              >
                标签
              </Button>
              <Button
                type="link"
                size="small"
                icon={<TeamOutlined />}
                onClick={() => {
                  setAclTarget(row);
                  setAclDraft((row.acl || []).map((e) => ({ ...e })));
                }}
                data-testid={`doc-acl-${row.id}`}
              >
                权限
              </Button>
              <Button type="link" size="small" danger icon={<DeleteOutlined />} onClick={() => confirmDelete([row])}>
                删除
              </Button>
            </>
          ) : null}
        </Space>
      ),
    },
  ];

  if (!kbId) {
    return <EmptyState title="未选择知识空间" description="请先从顶栏切换器选择知识空间。" />;
  }

  return (
    <div>
      <PageHeader
        title={`文档列表${kb ? ` · ${kb.name}` : ''}`}
        description="上传文档并跟踪解析状态；列表由 GET /api/kbs/{kbId}/documents/summaries 一次返回状态、页数与切片数，筛选/排序/搜索均在服务端完成。"
        breadcrumb={[{ title: '知识空间', to: '/kbs' }, { title: kb?.name || kbId }]}
        extra={
          canWrite ? (
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setUploadOpen(true)} data-testid="open-upload">
              上传文档
            </Button>
          ) : null
        }
      />

      <Space style={{ marginBottom: 12 }} wrap>
        <Input.Search
          allowClear
          placeholder="搜索标题 / 来源文件名 / ID（服务端）"
          style={{ width: 260 }}
          value={keywordInput}
          onChange={(e) => setKeywordInput(e.target.value)}
          onSearch={(v) => {
            setKeywordInput(v);
            setKeyword(v.trim());
            setPage(0);
          }}
          aria-label="搜索文档"
        />
        <Select
          style={{ width: 170 }}
          value={statusFilter}
          options={STATUS_FILTER_OPTIONS}
          onChange={(v) => {
            setStatusFilter(v);
            setPage(0);
          }}
          aria-label="按状态筛选"
        />
        <Input.Search
          allowClear
          placeholder="按标签精确筛选"
          style={{ width: 180 }}
          onSearch={(v) => {
            setTagFilter(v);
            setPage(0);
          }}
          onChange={(e) => {
            if (!e.target.value) {
              setTagFilter('');
              setPage(0);
            }
          }}
          aria-label="按标签筛选"
        />
        <Select
          style={{ width: 130 }}
          value={sortField}
          options={[
            { value: 'updatedAt', label: '按更新时间' },
            { value: 'createdAt', label: '按创建时间' },
            { value: 'title', label: '按标题' },
          ]}
          onChange={(v) => {
            setSortField(v);
            setPage(0);
          }}
          aria-label="排序字段"
        />
        <Select
          style={{ width: 120 }}
          value={sortOrder}
          options={[
            { value: 'desc', label: '降序' },
            { value: 'asc', label: '升序' },
          ]}
          onChange={(v) => {
            setSortOrder(v);
            setPage(0);
          }}
          aria-label="排序方向"
        />
        <Typography.Text type="secondary">共 {data?.total ?? 0} 篇（服务端筛选）</Typography.Text>
        {selectedKeys.length > 0 && canWrite ? (
          <Space>
            <Button size="small" danger icon={<DeleteOutlined />} onClick={() => confirmDelete(rows.filter((r) => selectedKeys.includes(r.id)))}>
              批量删除（{selectedKeys.length}）
            </Button>
            <Button size="small" onClick={() => setSelectedKeys([])}>
              取消选择
            </Button>
          </Space>
        ) : null}
      </Space>

      {error ? (
        <ErrorState error={error} onRetry={() => void refetch()} />
      ) : (
        <DataTable<DocumentSummary>
          tableKey="documents"
          columns={columns}
          dataSource={rows}
          rowKey="id"
          loading={isLoading || isFetching}
          scroll={{ x: 1450 }}
          rowSelection={canWrite ? { selectedRowKeys: selectedKeys, onChange: setSelectedKeys } : undefined}
          emptyText={
            <EmptyState
              title="没有符合条件的文档"
              description="上传 Markdown / PDF / HTML / TXT / CSV / Excel 文档，上传后立即解析；可调整筛选或搜索条件。"
              action={
                canWrite ? (
                  <Button type="primary" icon={<PlusOutlined />} onClick={() => setUploadOpen(true)}>
                    上传文档
                  </Button>
                ) : undefined
              }
            />
          }
          pagination={{
            current: page + 1,
            pageSize: size,
            total: data?.total ?? 0,
            showSizeChanger: true,
            pageSizeOptions: [10, 20, 50, 100],
            showTotal: (total) => `共 ${total} 篇文档`,
            onChange: (nextPage, nextSize) => {
              setPage(nextPage - 1);
              setSize(nextSize);
            },
          }}
        />
      )}

      <UploadModal
        kbId={kbId}
        open={uploadOpen}
        onClose={() => {
          setUploadOpen(false);
          invalidateDocs();
        }}
      />

      <Modal
        title={`编辑标签：${tagTarget?.title ?? ''}`}
        open={tagTarget !== null}
        onCancel={() => setTagTarget(null)}
        onOk={() =>
          tagMutation.mutate({
            doc: tagTarget as DocumentSummary,
            tags: tagDraft
              .split(',')
              .map((s) => s.trim())
              .filter(Boolean),
          })
        }
        confirmLoading={tagMutation.isPending}
        okText="保存"
        destroyOnHidden
      >
        <Input.TextArea rows={3} value={tagDraft} onChange={(e) => setTagDraft(e.target.value)} placeholder="逗号分隔，例如：制度, 2026" />
      </Modal>

      <Modal
        title={`文档权限：${aclTarget?.title ?? ''}`}
        open={aclTarget !== null}
        onCancel={() => setAclTarget(null)}
        onOk={() => {
          const err = validateAcl(aclDraft);
          if (err) {
            void message.warning(err);
            return;
          }
          aclMutation.mutate({ doc: aclTarget as DocumentSummary, acl: normalizeAcl(aclDraft) });
        }}
        confirmLoading={aclMutation.isPending}
        okText="保存权限"
        width={620}
        destroyOnHidden
        data-testid="doc-acl-modal"
      >
        <Typography.Paragraph type="secondary">
          文档级 ACL 与知识空间 ACL 合并判定；提交后后端在同一事务写入 outbox 并异步同步到切片与索引。
        </Typography.Paragraph>
        <AclEditor value={aclDraft} onChange={setAclDraft} ownerId={kb?.ownerId} />
      </Modal>
    </div>
  );
}
