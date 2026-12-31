import { useEffect, useMemo, useState } from 'react';
import {
  App,
  Button,
  Card,
  Col,
  Form,
  Input,
  Modal,
  Pagination,
  Row,
  Select,
  Space,
  Table,
  Tabs,
  Tag,
  Typography,
} from 'antd';
import { DeleteOutlined, EditOutlined, PlusOutlined, RestOutlined, TeamOutlined, UserAddOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useSearchParams } from 'react-router-dom';
import type { AclEntry, AddMemberPayload, CreateKbPayload, DeletedKb, Kb, KbMember, Permission, PrincipalType } from '@/api/types';
import { STRATEGY_LABELS } from '@/api/dictionaries';
import { kbApi } from '@/api/endpoints/kb';
import { metadataApi } from '@/api/endpoints/metadata';
import { AclEditor, normalizeAcl, validateAcl } from '@/components/common/AclEditor';
import { EmptyState } from '@/components/common/EmptyState';
import { ErrorState } from '@/components/common/ErrorState';
import { LoadingBlock } from '@/components/common/LoadingBlock';
import { PageHeader } from '@/components/common/PageHeader';
import { StatusTag } from '@/components/common/StatusTag';
import { useAppStore } from '@/stores/app';
import { useSessionStore } from '@/stores/session';
import { myPermission, permissionLabel } from '@/utils/acl';
import { formatDateTime } from '@/utils/format';
import { queryKeys } from '@/utils/queryKeys';

interface KbFormValues {
  name: string;
  description?: string;
  defaultStrategy?: string;
  chunkConfig?: string;
  visibility: 'private' | 'restricted';
  acl: AclEntry[];
}

function KbCard({
  kb,
  docCount,
  docCountLoading,
  onEnter,
  onEdit,
  onAcl,
  onArchive,
  canAdmin,
}: {
  kb: Kb;
  docCount?: number;
  docCountLoading: boolean;
  onEnter: () => void;
  onEdit: () => void;
  onAcl: () => void;
  onArchive: () => void;
  canAdmin: boolean;
}) {
  const user = useSessionStore((s) => s.user);
  const permission = myPermission(kb.acl, kb.ownerId, user);
  return (
    <Card
      className="kb-card"
      hoverable
      onClick={onEnter}
      title={<span data-testid={`kb-card-${kb.name}`}>{kb.name}</span>}
      extra={<StatusTag status={permission ?? 'NONE'} labels={{ ADMIN: 'ADMIN', WRITE: 'WRITE', READ: 'READ', NONE: '无权限' }} />}
      actions={[
        <Button key="enter" type="link" size="small" onClick={(e) => { e.stopPropagation(); onEnter(); }}>
          进入空间
        </Button>,
        <Button key="acl" type="link" size="small" icon={<TeamOutlined />} disabled={!canAdmin} onClick={(e) => { e.stopPropagation(); onAcl(); }}>
          成员与权限
        </Button>,
        <Button key="edit" type="link" size="small" icon={<EditOutlined />} disabled={!canAdmin} onClick={(e) => { e.stopPropagation(); onEdit(); }}>
          编辑
        </Button>,
        <Button key="archive" type="link" size="small" danger icon={<DeleteOutlined />} disabled={!canAdmin} onClick={(e) => { e.stopPropagation(); onArchive(); }}>
          归档
        </Button>,
      ]}
    >
      <Space direction="vertical" size={6} style={{ width: '100%' }}>
        {kb.description ? (
          <Typography.Paragraph style={{ marginBottom: 0 }} ellipsis={{ rows: 2, tooltip: kb.description }}>
            {kb.description}
          </Typography.Paragraph>
        ) : null}
        <Typography.Text type="secondary" className="mono">
          {kb.id}
        </Typography.Text>
        <div>
          <Typography.Text type="secondary">所有者：</Typography.Text>
          {kb.ownerId}
          <Typography.Text type="secondary" style={{ marginLeft: 12 }}>
            文档数：
          </Typography.Text>
          {docCountLoading ? '…' : docCount ?? '—'}
        </div>
        <div>
          <Typography.Text type="secondary">默认切分策略：</Typography.Text>
          {kb.defaultStrategy ? STRATEGY_LABELS[kb.defaultStrategy] || kb.defaultStrategy : '按文档类型自动选择'}
        </div>
        <div>
          <Typography.Text type="secondary">成员条目：</Typography.Text>
          {kb.acl && kb.acl.length > 0 ? (
            <Space size={4} wrap>
              {kb.acl.slice(0, 4).map((entry) => (
                <Tag key={`${entry.principalType}:${entry.principalId}`}>
                  {entry.principalType === 'ROLE' ? `@${entry.principalId}` : entry.principalId}:{entry.permission}
                </Tag>
              ))}
              {kb.acl.length > 4 ? <Tag>+{kb.acl.length - 4}</Tag> : null}
            </Space>
          ) : (
            '仅所有者可见'
          )}
        </div>
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          更新时间：{formatDateTime(kb.updatedAt)}
        </Typography.Text>
      </Space>
    </Card>
  );
}

/** Knowledge base list page (F-KB-01..04): cards, create, edit, members/ACL and soft archive. */
export default function KbsPage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { message, modal } = App.useApp();
  const [searchParams, setSearchParams] = useSearchParams();
  const user = useSessionStore((s) => s.user);
  const setCurrentKb = useAppStore((s) => s.setCurrentKb);
  const [keyword, setKeyword] = useState(searchParams.get('keyword') || '');
  const [queryKeyword, setQueryKeyword] = useState(searchParams.get('keyword') || '');
  const [page, setPage] = useState(0);
  const [pageSize, setPageSize] = useState(12);
  const [createOpen, setCreateOpen] = useState(false);
  const [editing, setEditing] = useState<Kb | null>(null);
  const [aclTarget, setAclTarget] = useState<Kb | null>(null);
  const [deletedOpen, setDeletedOpen] = useState(false);
  const [createForm] = Form.useForm<KbFormValues>();
  const [editForm] = Form.useForm<KbFormValues>();
  const [aclDraft, setAclDraft] = useState<AclEntry[]>([]);
  const [memberType, setMemberType] = useState<PrincipalType>('USER');
  const [memberId, setMemberId] = useState('');
  const [memberPermission, setMemberPermission] = useState<Permission>('READ');
  const visibility = Form.useWatch('visibility', createForm);

  const { data: dictionaries } = useQuery({
    queryKey: ['dictionaries'],
    queryFn: () => metadataApi.dictionaries(),
    staleTime: 300_000,
  });
  const strategyOptions = useMemo(() => {
    const list = dictionaries?.strategies?.length ? dictionaries.strategies : Object.keys(STRATEGY_LABELS);
    return list.map((value) => ({ value, label: `${STRATEGY_LABELS[value] || value}（${value}）` }));
  }, [dictionaries]);

  const { data: members, isLoading: membersLoading } = useQuery({
    queryKey: queryKeys.kbMembers(aclTarget?.id || 'none'),
    queryFn: () => kbApi.members(aclTarget!.id),
    enabled: aclTarget !== null,
  });

  useEffect(() => {
    const timer = setTimeout(() => {
      setQueryKeyword(keyword.trim());
      setPage(0);
    }, 300);
    return () => clearTimeout(timer);
  }, [keyword]);

  const { data, isLoading, error, refetch } = useQuery({
    queryKey: queryKeys.kbs({ keyword: queryKeyword, page, size: pageSize }),
    queryFn: () => kbApi.list({ q: queryKeyword || undefined, page, size: pageSize }),
  });
  const { data: allMine } = useQuery({
    queryKey: queryKeys.kbs({ page: 0, size: 100 }),
    queryFn: () => kbApi.list({ page: 0, size: 100 }),
    enabled: createOpen || editing !== null,
  });

  const items = data?.items ?? [];
  const filtered = items;
  const { data: docCounts, isLoading: docCountsLoading } = useQuery({
    queryKey: queryKeys.kbDocumentCounts(),
    queryFn: () => kbApi.documentCounts(),
    staleTime: 30_000,
  });
  const { data: deletedKbs, isLoading: deletedLoading } = useQuery({
    queryKey: queryKeys.deletedKbs(),
    queryFn: () => kbApi.deleted(),
    enabled: deletedOpen,
  });

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['kbs'] });
    void queryClient.invalidateQueries({ queryKey: ['kb'] });
    void queryClient.invalidateQueries({ queryKey: ['kb-members'] });
    void queryClient.invalidateQueries({ queryKey: ['deleted-kbs'] });
    void queryClient.invalidateQueries({ queryKey: ['kb-document-counts'] });
  };

  const createMutation = useMutation({
    mutationFn: async (values: KbFormValues) => {
      const payload: CreateKbPayload = { name: values.name.trim() };
      if (values.description?.trim()) payload.description = values.description.trim();
      if (values.defaultStrategy) payload.defaultStrategy = values.defaultStrategy;
      if (values.chunkConfig?.trim()) {
        try {
          payload.chunkConfig = JSON.parse(values.chunkConfig) as Record<string, unknown>;
        } catch {
          throw new Error('切分配置 chunkConfig 必须是合法 JSON 对象');
        }
      }
      const created = await kbApi.create(payload);
      if (values.visibility === 'restricted') {
        const entries = normalizeAcl(values.acl || []);
        if (entries.length > 0) {
          await kbApi.setAcl(created.id, entries);
        }
      }
      return created;
    },
    onSuccess: (created) => {
      void message.success(`知识空间「${created.name}」已创建`);
      setCreateOpen(false);
      createForm.resetFields();
      invalidate();
      void refetch();
    },
    onError: (err: Error & { code?: string }) => {
      if (err.code === 'RESOURCE_CONFLICT') {
        createForm.setFields([{ name: 'name', errors: ['同一所有者下已存在同名知识空间'] }]);
      }
      void message.error(err.message || '创建失败');
    },
  });

  const editMutation = useMutation({
    mutationFn: async (values: KbFormValues) => {
      if (!editing) throw new Error('no target');
      const payload: Partial<CreateKbPayload> = {
        name: values.name.trim(),
        description: values.description?.trim() ?? '',
        defaultStrategy: values.defaultStrategy,
      };
      if (values.chunkConfig?.trim()) {
        try {
          payload.chunkConfig = JSON.parse(values.chunkConfig) as Record<string, unknown>;
        } catch {
          throw new Error('切分配置 chunkConfig 必须是合法 JSON 对象');
        }
      } else {
        payload.chunkConfig = {};
      }
      return kbApi.update(editing.id, payload);
    },
    onSuccess: () => {
      void message.success('知识空间已更新');
      setEditing(null);
      invalidate();
    },
    onError: (err: Error) => void message.error(err.message || '更新失败'),
  });

  const aclMutation = useMutation({
    mutationFn: async (entries: AclEntry[]) => {
      if (!aclTarget) throw new Error('no target');
      return kbApi.setAcl(aclTarget.id, entries);
    },
    onSuccess: () => {
      void message.success('成员与权限已更新');
      setAclTarget(null);
      invalidate();
      void refetch();
    },
    onError: (err: Error) => void message.error(err.message || '权限更新失败'),
  });

  const addMemberMutation = useMutation({
    mutationFn: async (payload: AddMemberPayload) => {
      if (!aclTarget) throw new Error('no target');
      return kbApi.addMember(aclTarget.id, payload);
    },
    onSuccess: (next) => {
      void message.success('成员已添加/更新');
      if (aclTarget) queryClient.setQueryData(queryKeys.kbMembers(aclTarget.id), next);
      setMemberId('');
      invalidate();
    },
    onError: (err: Error) => void message.error(err.message || '添加成员失败'),
  });

  const removeMemberMutation = useMutation({
    mutationFn: async (member: KbMember) => {
      if (!aclTarget) throw new Error('no target');
      return kbApi.removeMember(aclTarget.id, member.principalType, member.principalId);
    },
    onSuccess: (next) => {
      void message.success('成员已移除');
      if (aclTarget) queryClient.setQueryData(queryKeys.kbMembers(aclTarget.id), next);
      invalidate();
    },
    onError: (err: Error) => void message.error(err.message || '移除成员失败'),
  });

  const archiveMutation = useMutation({
    mutationFn: async (payload: { kb: Kb; reason: string }) => kbApi.remove(payload.kb.id, true, payload.reason),
    onSuccess: () => {
      void message.success('知识空间已归档（软删除）');
      invalidate();
      void refetch();
    },
    onError: (err: Error) => void message.error(err.message || '归档失败'),
  });

  const restoreMutation = useMutation({
    mutationFn: (kbId: string) => kbApi.restore(kbId),
    onSuccess: (res) => {
      void message.success(`知识空间已恢复（同时恢复 ${res.restoredDocuments ?? 0} 篇文档）`);
      invalidate();
      void refetch();
    },
    onError: (err: Error) => void message.error(err.message || '恢复失败'),
  });

  const onArchive = (kb: Kb) => {
    let reason = '';
    modal.confirm({
      title: `确认归档知识空间「${kb.name}」？`,
      width: 520,
      content: (
        <div>
          <Typography.Paragraph>
            归档为软操作：该空间及其下全部文档（含切片与索引）将从默认列表移除，并写入审计日志。此操作不可在界面撤销。
          </Typography.Paragraph>
          <Input.TextArea
            placeholder="请输入归档原因（必填）"
            rows={3}
            onChange={(e) => {
              reason = e.target.value;
            }}
            data-testid="archive-reason"
          />
        </div>
      ),
      okText: '确认归档',
      okButtonProps: { danger: true },
      cancelText: '取消',
      onOk: async () => {
        if (!reason.trim()) {
          void message.warning('请填写归档原因');
          throw new Error('reason required');
        }
        await archiveMutation.mutateAsync({ kb, reason: reason.trim() });
      },
    });
  };

  const openCreate = () => {
    createForm.resetFields();
    createForm.setFieldsValue({ name: '', visibility: 'private', acl: [] });
    setCreateOpen(true);
  };

  const checkNameUnique = async (_: unknown, value: string) => {
    const name = (value || '').trim();
    if (!name || !user) return;
    const list = allMine?.items ?? [];
    const conflict = list.some((kb) => kb.ownerId === user.userId && kb.name === name && (!editing || kb.id !== editing.id));
    if (conflict) {
      return Promise.reject(new Error('同一所有者下已存在同名知识空间'));
    }
    return Promise.resolve();
  };

  const openAcl = (kb: Kb) => {
    setAclTarget(kb);
    setMemberType('USER');
    setMemberId('');
    setMemberPermission('READ');
    setAclDraft(kb.acl ? kb.acl.filter((e) => !(e.principalType === 'USER' && e.principalId === kb.ownerId && e.permission === 'ADMIN')) : []);
  };

  const submitAddMember = () => {
    const principalId = memberId.trim();
    if (!principalId) {
      void message.warning(memberType === 'ROLE' ? '请输入角色标识（如 editor / viewer）' : '请输入用户标识');
      return;
    }
    addMemberMutation.mutate({ principalType: memberType, principalId, permission: memberPermission });
  };

  const confirmRemoveMember = (member: KbMember) => {
    modal.confirm({
      title: `确认移除成员「${member.principalType === 'ROLE' ? `@${member.principalId}` : member.principalId}」？`,
      content: '移除后该成员/角色将失去此知识空间的访问权限，后端会异步同步 ACL 到切片与索引。',
      okText: '移除',
      okButtonProps: { danger: true },
      onOk: async () => {
        await removeMemberMutation.mutateAsync(member);
      },
    });
  };

  return (
    <div>
      <PageHeader
        title="知识空间"
        description="管理知识空间、成员与权限；点击卡片进入空间。列表数据来自 GET /api/kbs（分页从 0 开始）。"
        breadcrumb={[{ title: '知识空间' }]}
        extra={
          <>
            <Button icon={<RestOutlined />} onClick={() => setDeletedOpen(true)}>
              回收站
            </Button>
            <Button type="primary" icon={<PlusOutlined />} onClick={openCreate} data-testid="create-kb-button">
              新建知识空间
            </Button>
          </>
        }
      />
      <Space style={{ marginBottom: 12 }} wrap>
        <Input.Search
          allowClear
          placeholder="按名称/描述搜索（服务端）"
          style={{ width: 260 }}
          value={keyword}
          onChange={(e) => {
            setKeyword(e.target.value);
            const next = new URLSearchParams(searchParams);
            if (e.target.value) next.set('keyword', e.target.value);
            else next.delete('keyword');
            setSearchParams(next, { replace: true });
          }}
          onSearch={(v) => setKeyword(v)}
          data-testid="kb-search-input"
        />
        <Typography.Text type="secondary">共 {data?.total ?? 0} 个可见知识空间</Typography.Text>
      </Space>

      {isLoading ? (
        <LoadingBlock rows={6} />
      ) : error ? (
        <ErrorState error={error} onRetry={() => void refetch()} />
      ) : filtered.length === 0 ? (
        <EmptyState
          title={keyword ? '当前页没有匹配的知识空间' : '还没有知识空间'}
          description={keyword ? '清空搜索条件或翻页查看其他空间。' : '创建第一个知识空间后即可上传文档并开始构建。'}
          action={
            keyword ? (
              <Button onClick={() => setKeyword('')}>清空搜索</Button>
            ) : (
              <Button type="primary" onClick={openCreate}>
                新建知识空间
              </Button>
            )
          }
        />
      ) : (
        <>
          <Row gutter={[12, 12]}>
            {filtered.map((kb) => (
              <Col key={kb.id} xs={24} md={12} xl={8} xxl={6}>
                <KbCard
                  kb={kb}
                  docCount={docCounts?.[kb.id]}
                  docCountLoading={docCountsLoading}
                  canAdmin={myPermission(kb.acl, kb.ownerId, user) === 'ADMIN'}
                  onEnter={() => {
                    setCurrentKb(kb.id);
                    navigate(`/kbs/${kb.id}/documents`);
                  }}
                  onEdit={() => {
                    setEditing(kb);
                    editForm.setFieldsValue({
                      name: kb.name,
                      description: kb.description ?? '',
                      defaultStrategy: kb.defaultStrategy ?? undefined,
                      chunkConfig: kb.chunkConfig ? JSON.stringify(kb.chunkConfig, null, 2) : '',
                      visibility: 'private',
                      acl: [],
                    });
                  }}
                  onAcl={() => openAcl(kb)}
                  onArchive={() => onArchive(kb)}
                />
              </Col>
            ))}
          </Row>
          <div style={{ marginTop: 12, display: 'flex', justifyContent: 'flex-end' }}>
            <Pagination
              current={page + 1}
              pageSize={pageSize}
              total={data?.total ?? 0}
              showSizeChanger
              pageSizeOptions={[12, 24, 48]}
              showTotal={(total) => `共 ${total} 个知识空间`}
              onChange={(nextPage, nextSize) => {
                setPage(nextPage - 1);
                setPageSize(nextSize);
              }}
            />
          </div>
        </>
      )}

      <Modal
        title="新建知识空间"
        open={createOpen}
        onCancel={() => setCreateOpen(false)}
        onOk={() => createForm.submit()}
        confirmLoading={createMutation.isPending}
        okText="创建"
        destroyOnHidden
        width={620}
      >
        <Form<KbFormValues>
          form={createForm}
          layout="vertical"
          initialValues={{ name: '', description: '', chunkConfig: '', visibility: 'private', acl: [] }}
          onFinish={(values) => createMutation.mutate(values)}
        >
          <Form.Item
            label="名称"
            name="name"
            rules={[
              { required: true, message: '请输入知识空间名称' },
              { max: 120, message: '名称不超过 120 个字符' },
              { validator: checkNameUnique },
            ]}
            validateTrigger={['onBlur']}
          >
            <Input placeholder="例如：制度与手册知识库" data-testid="create-kb-name" />
          </Form.Item>
          <Form.Item label="描述" name="description" rules={[{ max: 500, message: '描述不超过 500 个字符' }]}>
            <Input.TextArea rows={2} placeholder="可选：知识空间用途说明" />
          </Form.Item>
          <Form.Item label="默认切分策略" name="defaultStrategy" extra="候选策略来自 GET /api/dictionaries（失败时回退本地字典）；留空时由后端按文档类型自动选择">
            <Select allowClear options={strategyOptions} placeholder="自动选择" />
          </Form.Item>
          <Form.Item label="切分配置（chunkConfig JSON，可选）" name="chunkConfig" extra='JSON 对象，例如 {"windowTokens": 400, "overlapRatio": 0.15}'>
            <Input.TextArea rows={3} placeholder="留空使用系统默认切分配置" />
          </Form.Item>
          <Form.Item label="可见范围" name="visibility">
            <Select
              options={[
                { value: 'private', label: '仅自己可见（默认，仅所有者 ADMIN）' },
                { value: 'restricted', label: '指定成员或角色可见' },
              ]}
            />
          </Form.Item>
          {visibility === 'restricted' ? (
            <Form.Item label="初始成员与权限" name="acl">
              <AclEditor ownerId={user?.userId} />
            </Form.Item>
          ) : null}
        </Form>
      </Modal>

      <Modal
        title={`编辑知识空间：${editing?.name ?? ''}`}
        open={editing !== null}
        onCancel={() => setEditing(null)}
        onOk={() => editForm.submit()}
        confirmLoading={editMutation.isPending}
        destroyOnHidden
      >
        <Form form={editForm} layout="vertical" onFinish={(values) => editMutation.mutate(values)}>
          <Form.Item
            label="名称"
            name="name"
            rules={[{ required: true, message: '请输入名称' }, { validator: checkNameUnique }]}
            validateTrigger={['onBlur']}
          >
            <Input />
          </Form.Item>
          <Form.Item label="描述" name="description" rules={[{ max: 500, message: '描述不超过 500 个字符' }]}>
            <Input.TextArea rows={2} placeholder="可选：知识空间用途说明" />
          </Form.Item>
          <Form.Item label="默认切分策略" name="defaultStrategy">
            <Select allowClear options={strategyOptions} placeholder="自动选择" />
          </Form.Item>
          <Form.Item label="切分配置（chunkConfig JSON）" name="chunkConfig" extra="留空将重置为空配置（使用系统默认值）">
            <Input.TextArea rows={3} placeholder='例如 {"windowTokens": 400}' />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        title="回收站（已归档知识空间）"
        open={deletedOpen}
        onCancel={() => setDeletedOpen(false)}
        footer={<Button onClick={() => setDeletedOpen(false)}>关闭</Button>}
        width={760}
      >
        <Typography.Paragraph type="secondary">
          归档为软删除；恢复会同时恢复归档时级联软删除的文档（GET /api/kbs/deleted · POST /api/kbs/&#123;id&#125;/restore）。恢复后如索引已清理，请在构建与快照页重新发起构建使检索生效。
        </Typography.Paragraph>
        <Table<DeletedKb>
          size="small"
          rowKey="id"
          loading={deletedLoading}
          dataSource={deletedKbs ?? []}
          pagination={false}
          locale={{ emptyText: '回收站为空' }}
          columns={[
            { title: '名称', dataIndex: 'name', width: 180 },
            { title: '描述', dataIndex: 'description', render: (v: string | null | undefined) => v || '—' },
            { title: '所有者', dataIndex: 'ownerId', width: 100 },
            { title: '归档时间', dataIndex: 'updatedAt', width: 170, render: (v: string) => formatDateTime(v) },
            {
              title: '操作',
              key: 'actions',
              width: 100,
              render: (_, kb) => (
                <Button
                  size="small"
                  type="link"
                  loading={restoreMutation.isPending}
                  onClick={() => restoreMutation.mutate(kb.id)}
                >
                  恢复
                </Button>
              ),
            },
          ]}
        />
      </Modal>

      <Modal
        title={`成员与权限：${aclTarget?.name ?? ''}`}
        open={aclTarget !== null}
        onCancel={() => setAclTarget(null)}
        footer={null}
        width={760}
        destroyOnHidden
      >
        <Tabs
          defaultActiveKey="members"
          items={[
            {
              key: 'members',
              label: '成员列表',
              children: (
                <Space direction="vertical" size={12} style={{ width: '100%' }}>
                  <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
                    成员列表来自 GET /api/kbs/&#123;id&#125;/members（含所有者）；新增与移除分别调用 POST /api/kbs/&#123;id&#125;/members 与
                    DELETE /api/kbs/&#123;id&#125;/members/&#123;principalType&#125;/&#123;principalId&#125;，后端会同步 ACL 到切片与索引。
                  </Typography.Paragraph>
                  <Table<KbMember>
                    size="small"
                    rowKey={(m) => `${m.principalType}:${m.principalId}`}
                    loading={membersLoading}
                    dataSource={members ?? []}
                    pagination={false}
                    locale={{ emptyText: '暂无成员（所有者默认拥有 ADMIN 权限）' }}
                    columns={[
                      {
                        title: '类型',
                        dataIndex: 'principalType',
                        width: 90,
                        render: (v: string) => <Tag color={v === 'ROLE' ? 'purple' : 'blue'}>{v === 'ROLE' ? '角色' : '用户'}</Tag>,
                      },
                      {
                        title: '成员',
                        key: 'principalId',
                        render: (_, m) => (
                          <Space size={4}>
                            <span>{m.principalType === 'ROLE' ? `@${m.principalId}` : m.principalId}</span>
                            {m.owner ? <Tag color="gold">所有者</Tag> : null}
                          </Space>
                        ),
                      },
                      {
                        title: '权限',
                        dataIndex: 'permission',
                        width: 100,
                        render: (v: string) => <StatusTag status={v} labels={{ ADMIN: 'ADMIN', WRITE: 'WRITE', READ: 'READ' }} />,
                      },
                      {
                        title: '操作',
                        key: 'actions',
                        width: 90,
                        render: (_, m) => (
                          <Button
                            size="small"
                            type="link"
                            danger
                            disabled={m.owner}
                            loading={removeMemberMutation.isPending}
                            onClick={() => confirmRemoveMember(m)}
                          >
                            移除
                          </Button>
                        ),
                      },
                    ]}
                  />
                  <Space wrap>
                    <Select
                      style={{ width: 110 }}
                      value={memberType}
                      onChange={(v) => setMemberType(v)}
                      options={[
                        { value: 'USER', label: '用户 USER' },
                        { value: 'ROLE', label: '角色 ROLE' },
                      ]}
                      aria-label="成员类型"
                    />
                    <Input
                      style={{ width: 220 }}
                      value={memberId}
                      onChange={(e) => setMemberId(e.target.value)}
                      onPressEnter={submitAddMember}
                      placeholder={memberType === 'ROLE' ? '角色标识，如 editor' : '用户标识，如 bob'}
                      aria-label="成员标识"
                    />
                    <Select
                      style={{ width: 130 }}
                      value={memberPermission}
                      onChange={(v) => setMemberPermission(v)}
                      options={[
                        { value: 'READ', label: 'READ 只读' },
                        { value: 'WRITE', label: 'WRITE 可写' },
                        { value: 'ADMIN', label: 'ADMIN 管理' },
                      ]}
                      aria-label="成员权限"
                    />
                    <Button
                      type="primary"
                      icon={<UserAddOutlined />}
                      loading={addMemberMutation.isPending}
                      onClick={submitAddMember}
                      data-testid="add-member-button"
                    >
                      添加 / 更新成员
                    </Button>
                  </Space>
                  <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                    同一主体重复添加会覆盖其权限；当前登录用户：{user?.userId}（{permissionLabel(myPermission(aclTarget?.acl, aclTarget?.ownerId, user))}）。
                  </Typography.Text>
                </Space>
              ),
            },
            {
              key: 'acl',
              label: '批量编辑 ACL',
              children: (
                <Space direction="vertical" size={12} style={{ width: '100%' }}>
                  <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
                    批量编辑会调用 PUT /api/kbs/&#123;id&#125;/acl 整体替换 ACL；保存后后端在同一事务写入 outbox 并异步同步到切片与索引。
                  </Typography.Paragraph>
                  <AclEditor value={aclDraft} onChange={setAclDraft} ownerId={aclTarget?.ownerId} />
                  <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8 }}>
                    <Button onClick={() => setAclTarget(null)}>取消</Button>
                    <Button
                      type="primary"
                      loading={aclMutation.isPending}
                      onClick={() => {
                        const err = validateAcl(aclDraft);
                        if (err) {
                          void message.warning(err);
                          return;
                        }
                        aclMutation.mutate(normalizeAcl(aclDraft));
                      }}
                    >
                      保存权限
                    </Button>
                  </div>
                </Space>
              ),
            },
          ]}
        />
      </Modal>
    </div>
  );
}
