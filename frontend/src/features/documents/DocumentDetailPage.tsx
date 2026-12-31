import { useState } from 'react';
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
  Space,
  Table,
  Tag,
  Typography,
  Upload,
} from 'antd';
import {
  CloudSyncOutlined,
  DeleteOutlined,
  EditOutlined,
  PartitionOutlined,
  ReloadOutlined,
  SyncOutlined,
  UploadOutlined,
} from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams } from 'react-router-dom';
import { documentsApi } from '@/api/endpoints/documents';
import { kbApi } from '@/api/endpoints/kb';
import { ErrorState } from '@/components/common/ErrorState';
import { JsonBlock } from '@/components/common/JsonBlock';
import { LoadingBlock } from '@/components/common/LoadingBlock';
import { PageHeader } from '@/components/common/PageHeader';
import { StatusTag } from '@/components/common/StatusTag';
import { usePermission } from '@/hooks/usePermission';
import { useAppStore } from '@/stores/app';
import { formatDateTime, formatRate, truncateText } from '@/utils/format';
import { queryKeys } from '@/utils/queryKeys';
import { deriveDocumentStatus } from './documentStatus';

function num(value: unknown): number | undefined {
  return typeof value === 'number' && Number.isFinite(value) ? value : undefined;
}

/** Document detail page (F-DOC-05 / F-DOC-06): basic info, three-gate parse report, revisions and operations. */
export default function DocumentDetailPage() {
  const { kbId = '', docId = '' } = useParams();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { message, modal } = App.useApp();
  const canWrite = usePermission('doc:write');
  const addRecentBuild = useAppStore((s) => s.addRecentBuild);
  const [editOpen, setEditOpen] = useState(false);
  const [revisionOpen, setRevisionOpen] = useState(false);
  const [revisionFile, setRevisionFile] = useState<File | null>(null);
  const [form] = Form.useForm<{ title: string; tags: string; sourceUrl?: string; sourcePath?: string }>();

  const { data, isLoading, error, refetch } = useQuery({
    queryKey: queryKeys.document(docId),
    queryFn: () => documentsApi.get(docId),
    enabled: Boolean(docId),
  });
  const { data: revisions } = useQuery({
    queryKey: queryKeys.documentRevisions(docId, { page: 0, size: 20 }),
    queryFn: () => documentsApi.revisions(docId, { page: 0, size: 20 }),
    enabled: Boolean(docId),
  });
  const { data: chunks } = useQuery({
    queryKey: queryKeys.chunks(docId),
    queryFn: () => documentsApi.chunks(docId),
    enabled: Boolean(docId),
  });
  const { data: kb } = useQuery({
    queryKey: queryKeys.kb(kbId),
    queryFn: () => kbApi.get(kbId),
    enabled: Boolean(kbId),
  });

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['document', docId] });
    void queryClient.invalidateQueries({ queryKey: ['document-revisions', docId] });
    void queryClient.invalidateQueries({ queryKey: ['chunks', docId] });
    void queryClient.invalidateQueries({ queryKey: ['documents', kbId] });
    void queryClient.invalidateQueries({ queryKey: ['document-chunk-count', docId] });
  };

  const updateMutation = useMutation({
    mutationFn: (values: { title: string; tags: string; sourceUrl?: string; sourcePath?: string }) => {
      const baseMeta = { ...((data?.document.metadata as Record<string, unknown> | null) ?? {}) };
      const sourceUrl = values.sourceUrl?.trim();
      const sourcePath = values.sourcePath?.trim();
      if (sourceUrl) baseMeta.sourceUrl = sourceUrl;
      else delete baseMeta.sourceUrl;
      if (sourcePath) baseMeta.sourcePath = sourcePath;
      else delete baseMeta.sourcePath;
      return documentsApi.update(docId, {
        title: values.title.trim(),
        tags: values.tags
          .split(',')
          .map((s) => s.trim())
          .filter(Boolean),
        metadata: baseMeta,
      });
    },
    onSuccess: () => {
      void message.success('文档信息已更新');
      setEditOpen(false);
      invalidate();
    },
    onError: (err: Error) => void message.error(err.message || '更新失败'),
  });

  const rebuildMutation = useMutation({
    mutationFn: () => documentsApi.rebuild(docId),
    onSuccess: (res) => {
      void message.success('已触发重建');
      addRecentBuild({ taskId: res.buildTaskId, kbId, snapshotId: null, createdAt: new Date().toISOString() });
      navigate(`/kbs/${kbId}/builds?task=${res.buildTaskId}`);
    },
    onError: (err: Error & { code?: string }) => {
      if (err.code === 'BUILD_LOCKED') void message.warning('该知识空间已有构建进行中');
      else void message.error(err.message || '重建失败');
    },
  });

  const deleteMutation = useMutation({
    mutationFn: () => documentsApi.remove(docId),
    onSuccess: () => {
      void message.success('文档已软删除');
      void queryClient.invalidateQueries({ queryKey: ['documents', kbId] });
      navigate(`/kbs/${kbId}/documents`);
    },
    onError: (err: Error) => void message.error(err.message || '删除失败'),
  });

  const revisionMutation = useMutation({
    mutationFn: async (file: File) => documentsApi.uploadNewRevision(docId, file),
    onSuccess: (res) => {
      if (res.parseStatus === 'FAILED') {
        void message.warning(`新版本解析失败：${res.failureReason || res.errorCode}`);
      } else {
        void message.success('新版本已上传并解析，构建后生效（活动版本由构建成功后切换）');
      }
      setRevisionOpen(false);
      setRevisionFile(null);
      invalidate();
    },
    onError: (err: Error) => void message.error(err.message || '上传新版本失败'),
  });

  const reparseMutation = useMutation({
    mutationFn: (revisionId: string) => documentsApi.reparse(docId, revisionId),
    onSuccess: (res) => {
      if (res.parseStatus === 'FAILED') {
        void message.warning(`重新解析失败：${res.failureReason || res.errorCode}`);
      } else {
        void message.success(`重新解析完成（状态：${res.parseStatus}，页数：${res.pageCount ?? '—'}）`);
      }
      invalidate();
    },
    onError: (err: Error & { code?: string }) => void message.error(err.message || '重新解析失败'),
  });

  const sourceSyncMutation = useMutation({
    mutationFn: () => documentsApi.sourceSync(docId),
    onSuccess: (res) => {
      if (!res.checked) {
        void message.info(res.reason === 'no_external_source' ? '该文档没有可轮询的外部来源（metadata.sourceUrl / sourceUri / sourcePath 或 http/file URI）' : `来源未检查：${res.reason || '未知原因'}`);
      } else if (res.changed) {
        if (!res.contentFetched) {
          void message.warning(`检测到来源更新（${formatDateTime(res.remoteUpdatedAt)}），但内容拉取失败：${res.reason || '未知原因'}`);
        } else if (res.parseStatus === 'FAILED') {
          void message.warning(`已拉取来源更新并创建版本 ${res.version ?? '—'}，但解析失败，请查看版本历史`);
        } else if (res.buildTaskId) {
          void message.success(`已拉取来源更新并创建版本 ${res.version ?? '—'}（${formatDateTime(res.remoteUpdatedAt)}），已触发增量构建`);
        } else if (res.buildError) {
          void message.warning(`已拉取来源更新并创建版本 ${res.version ?? '—'}，但触发构建失败：${res.buildError}`);
        } else {
          void message.success(`已拉取来源更新并创建版本 ${res.version ?? '—'}（${formatDateTime(res.remoteUpdatedAt)}）`);
        }
      } else if (res.reason === 'source_timestamp_unavailable') {
        void message.warning('无法从来源获取更新时间（HTTP Last-Modified 或文件 mtime）');
      } else {
        void message.info(`来源未变更（最近更新时间：${formatDateTime(res.remoteUpdatedAt)}）`);
      }
      invalidate();
    },
    onError: (err: Error) => void message.error(err.message || '来源同步检查失败'),
  });

  if (isLoading) return <LoadingBlock rows={8} />;
  if (error || !data) return <ErrorState error={error} onRetry={() => void refetch()} />;

  const doc = data.document;
  const latest = data.latestRevision;
  const active = data.activeRevision;
  const status = deriveDocumentStatus(doc, latest, active);
  const meta = (latest?.parseMeta || {}) as Record<string, unknown>;
  const missingPages = Array.isArray(meta.missingPages) ? (meta.missingPages as number[]) : [];
  const degradeActions = Array.isArray(meta.degradeActions) ? (meta.degradeActions as string[]) : [];
  const ocr = (meta.ocr || null) as Record<string, unknown> | null;

  const chunkList = chunks ?? [];
  const maxTokens = chunkList.reduce((m, c) => Math.max(m, c.tokenCount), 0);
  const minTokens = chunkList.length > 0 ? chunkList.reduce((m, c) => Math.min(m, c.tokenCount), Number.MAX_SAFE_INTEGER) : 0;
  const strategyVersions = Array.from(new Set(chunkList.map((c) => c.strategyVersion).filter(Boolean)));
  const embeddingVersions = Array.from(new Set(chunkList.map((c) => c.embeddingVersion).filter(Boolean)));
  const oversized = chunkList.filter((c) => c.tokenCount > 1024).length;

  const parseIssues: string[] = [];
  const blankRatio = num(meta.blankPageRatio);
  const replacementRatio = num(meta.replacementCharRatio);
  if (blankRatio !== undefined && blankRatio > 0.3) parseIssues.push(`空白页占比 ${formatRate(blankRatio)} 超过 0.30`);
  if (replacementRatio !== undefined && replacementRatio > 0.05) parseIssues.push(`替换字符占比 ${formatRate(replacementRatio)} 超过 0.05`);
  if (missingPages.length > 0) parseIssues.push(`部分页面解析失败，缺页页码：${missingPages.join(', ')}`);

  const chunkIssues: string[] = [];
  if (chunkList.length === 0) chunkIssues.push('尚未切分或尚未构建');
  if (oversized > 0) chunkIssues.push(`存在 ${oversized} 个超长块（token > 1024）`);

  const filePassed = Boolean(doc.sourceName && doc.fileType);
  const parsePassed = latest?.parseStatus === 'PARSED';
  const chunkPassed = chunkList.length > 0 && oversized === 0;

  return (
    <div>
      <PageHeader
        title={doc.title}
        description={
          <Space size={8} wrap>
            <StatusTag status={status.label} colorMap={{ [status.label]: status.color === 'default' ? 'default' : status.color }} />
            <Typography.Text type="secondary" className="mono">
              {doc.id}
            </Typography.Text>
            {active?.version ? <Tag>活动版本 v{active.version}</Tag> : <Tag>未构建</Tag>}
          </Space>
        }
        breadcrumb={[
          { title: '知识空间', to: '/kbs' },
          { title: kb?.name || kbId, to: `/kbs/${kbId}/documents` },
          { title: '文档详情' },
        ]}
        extra={
          <>
            <Button icon={<PartitionOutlined />} onClick={() => navigate(`/kbs/${kbId}/documents/${docId}/chunks`)}>
              切片查看器
            </Button>
            {canWrite ? (
              <>
                <Button
                  icon={<EditOutlined />}
                  onClick={() => {
                    const meta = (doc.metadata ?? {}) as Record<string, unknown>;
                    form.setFieldsValue({
                      title: doc.title,
                      tags: (doc.tags || []).join(', '),
                      sourceUrl: typeof meta.sourceUrl === 'string' ? meta.sourceUrl : '',
                      sourcePath: typeof meta.sourcePath === 'string' ? meta.sourcePath : '',
                    });
                    setEditOpen(true);
                  }}
                >
                  编辑信息
                </Button>
                <Button icon={<UploadOutlined />} onClick={() => setRevisionOpen(true)}>
                  上传新版本
                </Button>
                <Button icon={<CloudSyncOutlined />} loading={sourceSyncMutation.isPending} onClick={() => sourceSyncMutation.mutate()}>
                  同步来源
                </Button>
                <Button icon={<SyncOutlined />} loading={rebuildMutation.isPending} onClick={() => rebuildMutation.mutate()}>
                  重建切片
                </Button>
                <Button
                  danger
                  icon={<DeleteOutlined />}
                  onClick={() =>
                    modal.confirm({
                      title: `确认删除文档「${doc.title}」？`,
                      content: '将软删除该文档及其全部版本，并从三端索引中异步清理切片；操作会写入审计日志。',
                      okText: '确认删除',
                      okButtonProps: { danger: true },
                      onOk: async () => {
                        await deleteMutation.mutateAsync();
                      },
                    })
                  }
                >
                  删除
                </Button>
              </>
            ) : null}
          </>
        }
      />

      {status.key === 'PARSE_FAILED' ? (
        <Alert
          type="error"
          showIcon
          style={{ marginBottom: 12 }}
          message="解析失败"
          description={
            <Space direction="vertical" size={2}>
              <span>失败原因：{latest?.parseError || '未知原因'}</span>
              <span>已生成解析失败人工复核任务（PARSE_FAIL），可在复核中心查看或重新解析。</span>
            </Space>
          }
        />
      ) : null}

      <Row gutter={[12, 12]}>
        <Col span={24}>
          <Card size="small" title="基本信息">
            <Descriptions size="small" column={3} bordered>
              <Descriptions.Item label="标题">{doc.title}</Descriptions.Item>
              <Descriptions.Item label="来源文件">{doc.sourceName || '—'}</Descriptions.Item>
              <Descriptions.Item label="文件类型">{doc.fileType || '—'}</Descriptions.Item>
              <Descriptions.Item label="标签">
                {(doc.tags || []).length > 0 ? (doc.tags || []).map((t) => <Tag key={t}>{t}</Tag>) : '—'}
              </Descriptions.Item>
              <Descriptions.Item label="创建人">{doc.createdBy || '—'}</Descriptions.Item>
              <Descriptions.Item label="创建时间">{formatDateTime(doc.createdAt)}</Descriptions.Item>
              <Descriptions.Item label="活动版本">{active ? `v${active.version}（${active.id}）` : '未构建'}</Descriptions.Item>
              <Descriptions.Item label="最新版本">{latest ? `v${latest.version}（${latest.status}）` : '—'}</Descriptions.Item>
              <Descriptions.Item label="索引完成时间">{formatDateTime(doc.indexedAt)}</Descriptions.Item>
              <Descriptions.Item label="索引快照">{doc.indexSnapshotId || '—'}</Descriptions.Item>
              <Descriptions.Item label="更新时间">{formatDateTime(doc.updatedAt)}</Descriptions.Item>
              <Descriptions.Item label="来源更新时间">
                {formatDateTime((doc.metadata?.sourceUpdatedAt as string | undefined) ?? null)}
              </Descriptions.Item>
              <Descriptions.Item label="ACL 条目">{(doc.acl || []).length} 条</Descriptions.Item>
            </Descriptions>
          </Card>
        </Col>

        <Col span={24}>
          <Card size="small" title="解析报告（三道校验关卡）">
            <Row gutter={[12, 12]}>
              <Col span={8}>
                <Card size="small" type="inner" title="① 文件检查（上传关）">
                  <Space direction="vertical" size={4}>
                    <StatusTag status={filePassed ? '通过' : '未通过'} colorMap={{ 通过: 'success', 未通过: 'error' }} />
                    <Typography.Text type="secondary">
                      魔数嗅探与空文件/超限检查在上传接口完成；入库类型：{doc.fileType || '—'}，来源：{doc.sourceName || '—'}。
                    </Typography.Text>
                  </Space>
                </Card>
              </Col>
              <Col span={8}>
                <Card size="small" type="inner" title="② 解析检查（解析关）">
                  <Space direction="vertical" size={4} style={{ width: '100%' }}>
                    <StatusTag status={parsePassed ? '通过' : '未通过'} colorMap={{ 通过: 'success', 未通过: 'error' }} />
                    <Descriptions size="small" column={2}>
                      <Descriptions.Item label="页数">{latest?.pageCount ?? num(meta.pageCount) ?? '—'}</Descriptions.Item>
                      <Descriptions.Item label="有效字符">{num(meta.totalChars) ?? '—'}</Descriptions.Item>
                      <Descriptions.Item label="空白页">{num(meta.blankPages) ?? '—'}</Descriptions.Item>
                      <Descriptions.Item label="空白页占比">
                        {blankRatio !== undefined ? formatRate(blankRatio) : '—'}
                      </Descriptions.Item>
                      <Descriptions.Item label="替换字符占比">
                        {replacementRatio !== undefined ? formatRate(replacementRatio) : '—'}
                      </Descriptions.Item>
                      <Descriptions.Item label="缺页页码">{missingPages.length > 0 ? missingPages.join(', ') : '无'}</Descriptions.Item>
                    </Descriptions>
                    {degradeActions.length > 0 ? (
                      <Typography.Text type="warning">降级动作：{degradeActions.join('、')}</Typography.Text>
                    ) : null}
                    {ocr ? (
                      <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                        OCR：{String(ocr.engine ?? '—')}
                        {typeof ocr.confusionRate === 'number' ? `，混淆率 ${formatRate(ocr.confusionRate)}` : ''}
                        {typeof ocr.expectedChars === 'number' ? `（${String(ocr.correctChars ?? '')}/${ocr.expectedChars} 字符）` : ''}
                      </Typography.Text>
                    ) : null}
                    {parseIssues.length > 0 ? (
                      <Alert type="warning" showIcon message="问题条目" description={<ul style={{ margin: 0, paddingLeft: 18 }}>{parseIssues.map((i) => <li key={i}>{i}</li>)}</ul>} />
                    ) : (
                      <Typography.Text type="secondary">未发现空白页、替换字符或缺页问题。</Typography.Text>
                    )}
                  </Space>
                </Card>
              </Col>
              <Col span={8}>
                <Card size="small" type="inner" title="③ 切分检查（切分关）">
                  <Space direction="vertical" size={4} style={{ width: '100%' }}>
                    <StatusTag status={chunkPassed ? '通过' : '待处理'} colorMap={{ 通过: 'success', 待处理: 'warning' }} />
                    <Descriptions size="small" column={2}>
                      <Descriptions.Item label="切片数">{chunkList.length}</Descriptions.Item>
                      <Descriptions.Item label="Token 范围">
                        {chunkList.length > 0 ? `${minTokens} ~ ${maxTokens}` : '—'}
                      </Descriptions.Item>
                      <Descriptions.Item label="策略版本" span={2}>
                        {strategyVersions.length > 0 ? strategyVersions.map((v) => <Tag key={v as string}>{v}</Tag>) : '—'}
                      </Descriptions.Item>
                      <Descriptions.Item label="Embedding 版本" span={2}>
                        {embeddingVersions.length > 0 ? embeddingVersions.map((v) => <Tag key={v as string}>{v}</Tag>) : '—'}
                      </Descriptions.Item>
                    </Descriptions>
                    {chunkIssues.length > 0 ? (
                      <Alert type="warning" showIcon message="问题条目" description={<ul style={{ margin: 0, paddingLeft: 18 }}>{chunkIssues.map((i) => <li key={i}>{i}</li>)}</ul>} />
                    ) : (
                      <Typography.Text type="secondary">切片均为非空、未超长且可独立理解。</Typography.Text>
                    )}
                  </Space>
                </Card>
              </Col>
            </Row>
          </Card>
        </Col>

        <Col span={24}>
          <Card size="small" title={`版本历史（${revisions?.total ?? 0}）`}>
            <Table
              size="small"
              rowKey="id"
              pagination={false}
              dataSource={revisions?.items ?? []}
              columns={[
                { title: '版本', dataIndex: 'version', width: 70, render: (v: number, r) => <Space>{`v${v}`}{r.id === doc.activeRevisionId ? <Tag color="green">活动</Tag> : null}</Space> },
                { title: '状态', dataIndex: 'status', width: 110, render: (v: string) => <StatusTag status={v} /> },
                { title: '解析状态', dataIndex: 'parseStatus', width: 110, render: (v: string | null) => v || '—' },
                { title: '页数', dataIndex: 'pageCount', width: 70, render: (v: number | null) => v ?? '—' },
                { title: '创建人', dataIndex: 'createdBy', width: 100 },
                { title: '创建时间', dataIndex: 'createdAt', width: 170, render: (v: string) => formatDateTime(v) },
                { title: '解析错误', dataIndex: 'parseError', ellipsis: true, render: (v: string | null) => (v ? <Typography.Text type="danger">{truncateText(v, 80)}</Typography.Text> : '—') },
                {
                  title: '操作',
                  key: 'actions',
                  width: 110,
                  render: (_, r) => (
                    <Button
                      size="small"
                      type="link"
                      icon={<ReloadOutlined />}
                      disabled={!canWrite}
                      loading={reparseMutation.isPending && reparseMutation.variables === r.id}
                      onClick={() => reparseMutation.mutate(r.id)}
                      title="使用已存储的原始文件重新解析该版本（POST /api/documents/{id}/revisions/{revisionId}/reparse）"
                    >
                      重新解析
                    </Button>
                  ),
                },
              ]}
            />
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              切片接口 GET /api/documents/&#123;id&#125;/chunks 返回活动版本（或最新版本）的切片；历史版本切片可在“切片管理 → 跨版本对照”中查看。重新解析会复用已存储的原始文件并更新该版本的解析结果与 parseMeta。
            </Typography.Text>
          </Card>
        </Col>

        <Col span={24}>
          <Card size="small" title="解析元数据（parseMeta）">
            <JsonBlock value={latest?.parseMeta ?? {}} maxHeight={220} />
          </Card>
        </Col>
      </Row>

      <Modal title="编辑文档信息" open={editOpen} onCancel={() => setEditOpen(false)} onOk={() => form.submit()} confirmLoading={updateMutation.isPending} destroyOnHidden>
        <Form form={form} layout="vertical" onFinish={(values) => updateMutation.mutate(values)}>
          <Form.Item label="标题" name="title" rules={[{ required: true, message: '请输入标题' }]}>
            <Input />
          </Form.Item>
          <Form.Item label="标签" name="tags" extra="逗号分隔">
            <Input placeholder="例如：制度, 2026" />
          </Form.Item>
          <Form.Item
            label="外部来源 URL（sourceUrl）"
            name="sourceUrl"
            extra="可选：用于 D-11 来源变更轮询（http/https，通过 Last-Modified 判断变更）"
            rules={[{ pattern: /^https?:\/\/.+/i, message: '请输入 http:// 或 https:// 开头的地址' }]}
          >
            <Input placeholder="例如：https://wiki.example.com/pages/123" allowClear />
          </Form.Item>
          <Form.Item
            label="外部来源文件路径（sourcePath）"
            name="sourcePath"
            extra="可选：本地/共享文件路径（绝对路径或 file: URI，按文件 mtime 判断变更）；与 URL 二选一即可"
            rules={[{ pattern: /^(file:|[A-Za-z]:[\\/]|\/).+/i, message: '请输入绝对路径或 file: URI' }]}
          >
            <Input placeholder="例如：D://docs//policy.md 或 /data/docs/policy.md" allowClear />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        title="上传新版本"
        open={revisionOpen}
        onCancel={() => setRevisionOpen(false)}
        onOk={() => {
          if (!revisionFile) {
            void message.warning('请选择文件');
            return;
          }
          revisionMutation.mutate(revisionFile);
        }}
        confirmLoading={revisionMutation.isPending}
        okText="上传并解析"
        destroyOnHidden
      >
        <Typography.Paragraph type="secondary">
          新版本会创建新的 revision（从 DRAFT 起步）并立即解析；只有构建成功后才会通过 CAS 切换活动版本，旧版本保持不变。
        </Typography.Paragraph>
        <Upload
          maxCount={1}
          beforeUpload={(file) => {
            setRevisionFile(file);
            return false;
          }}
          onRemove={() => setRevisionFile(null)}
        >
          <Button icon={<UploadOutlined />}>选择文件</Button>
        </Upload>
      </Modal>
    </div>
  );
}
