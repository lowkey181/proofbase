import { useMemo, useState } from 'react';
import { Button, Card, DatePicker, Form, Input, Select, Space, Tag, Typography } from 'antd';
import { ReloadOutlined, SearchOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import dayjs, { type Dayjs } from 'dayjs';
import { CHANGE_TYPE_LABELS } from '@/api/dictionaries';
import { opsApi } from '@/api/endpoints/ops';
import { CopyableText } from '@/components/common/CopyableText';
import { DataTable } from '@/components/common/DataTable';
import { EmptyState } from '@/components/common/EmptyState';
import { ErrorState } from '@/components/common/ErrorState';
import { JsonBlock } from '@/components/common/JsonBlock';
import { PageHeader } from '@/components/common/PageHeader';
import { formatDateTime } from '@/utils/format';
import { queryKeys } from '@/utils/queryKeys';
import type { AuditLog, AuditQuery } from '@/api/types';

interface FilterForm {
  docId?: string;
  changeType?: string;
  operator?: string;
  traceId?: string;
  range?: [Dayjs | null, Dayjs | null] | null;
}

/** Audit log page (F-AUDIT-01..03): combined filters, server pagination and expandable full records. */
export default function AuditLogPage() {
  const [form] = Form.useForm<FilterForm>();
  const [page, setPage] = useState(0);
  const [size, setSize] = useState(20);
  const [applied, setApplied] = useState<AuditQuery>({});

  const query: AuditQuery = useMemo(() => ({ ...applied, page, size }), [applied, page, size]);
  const { data, isLoading, error, refetch, isFetching } = useQuery({
    queryKey: queryKeys.auditLogs(applied, { page, size }),
    queryFn: () => opsApi.auditLogs(query),
  });

  const onSearch = (values: FilterForm) => {
    const next: AuditQuery = {};
    if (values.docId?.trim()) next.docId = values.docId.trim();
    if (values.changeType) next.changeType = values.changeType;
    if (values.operator?.trim()) next.operator = values.operator.trim();
    if (values.traceId?.trim()) next.traceId = values.traceId.trim();
    if (values.range && values.range[0] && values.range[1]) {
      next.from = values.range[0].toISOString();
      next.to = values.range[1].toISOString();
    }
    setApplied(next);
    setPage(0);
  };

  const onReset = () => {
    form.resetFields();
    setApplied({});
    setPage(0);
  };

  const renderDetail = (record: AuditLog) => {
    let detail: unknown = record.detail;
    if (record.detail) {
      try {
        detail = JSON.parse(record.detail);
      } catch {
        detail = record.detail;
      }
    }
    return (
      <Space direction="vertical" size={8} style={{ width: '100%' }}>
        <Typography.Text type="secondary">完整审计记录</Typography.Text>
        <JsonBlock value={{ ...record, detail }} maxHeight={260} />
      </Space>
    );
  };

  return (
    <div>
      <PageHeader
        title="审计日志"
        description="按文档、变更类型、操作人、时间范围与 traceId 组合检索写操作审计记录（GET /api/audit-logs）。"
        breadcrumb={[{ title: '运营' }, { title: '审计日志' }]}
        extra={
          <Button icon={<ReloadOutlined />} onClick={() => void refetch()}>
            刷新
          </Button>
        }
      />

      <Card size="small" style={{ marginBottom: 12 }}>
        <Form<FilterForm> form={form} layout="inline" onFinish={onSearch} style={{ rowGap: 8 }}>
          <Form.Item label="文档 ID" name="docId">
            <Input allowClear placeholder="docId" style={{ width: 180 }} />
          </Form.Item>
          <Form.Item label="变更类型" name="changeType">
            <Select
              allowClear
              placeholder="全部"
              style={{ width: 150 }}
              options={Object.entries(CHANGE_TYPE_LABELS).map(([value, label]) => ({ value, label: `${label}（${value}）` }))}
            />
          </Form.Item>
          <Form.Item label="操作人" name="operator">
            <Input allowClear placeholder="operator" style={{ width: 140 }} />
          </Form.Item>
          <Form.Item label="traceId" name="traceId">
            <Input allowClear placeholder="traceId" style={{ width: 220 }} />
          </Form.Item>
          <Form.Item label="时间范围" name="range">
            <DatePicker.RangePicker showTime style={{ width: 340 }} />
          </Form.Item>
          <Form.Item>
            <Space>
              <Button type="primary" htmlType="submit" icon={<SearchOutlined />} data-testid="audit-search">
                查询
              </Button>
              <Button onClick={onReset}>重置</Button>
            </Space>
          </Form.Item>
        </Form>
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          时间范围按 ISO-8601 时间（UTC）传给后端；界面按本地时区展示。示例：{dayjs().startOf('day').toISOString()} ~ {dayjs().toISOString()}
        </Typography.Text>
      </Card>

      {error ? (
        <ErrorState error={error} onRetry={() => void refetch()} />
      ) : (
        <DataTable<AuditLog>
          tableKey="audit-logs"
          rowKey="id"
          loading={isLoading || isFetching}
          dataSource={data?.items ?? []}
          scroll={{ x: 1300 }}
          emptyText={<EmptyState title="没有匹配的审计记录" description="调整筛选条件或清空时间范围后重试；上传、删除、发布、回滚、ACL 变更、复核回写等写操作都会记录审计。" />}
          expandable={{ expandedRowRender: renderDetail, rowExpandable: (record) => Boolean(record) }}
          pagination={{
            current: page + 1,
            pageSize: size,
            total: data?.total ?? 0,
            showSizeChanger: true,
            pageSizeOptions: [20, 50, 100],
            showTotal: (total) => `共 ${total} 条审计记录`,
            onChange: (p, s) => {
              setPage(p - 1);
              setSize(s);
            },
          }}
          columns={[
            { title: '时间', dataIndex: 'timestamp', width: 170, render: (v: string) => formatDateTime(v) },
            { title: '操作人', dataIndex: 'operator', width: 100, render: (v: string | null) => v || '—' },
            { title: '对象（doc_id）', dataIndex: 'doc_id', width: 190, render: (v: string | null) => (v ? <span className="mono" style={{ fontSize: 11 }}>{v}</span> : '—') },
            { title: '变更类型', dataIndex: 'change_type', width: 130, render: (v: string) => <Tag color="blue">{CHANGE_TYPE_LABELS[v] || v}</Tag> },
            {
              title: '结果',
              dataIndex: 'result',
              width: 100,
              render: (v: string | null) => {
                const value = (v || '').toUpperCase();
                return value === 'SUCCESS' || value === 'OK' ? <Tag color="green">成功</Tag> : <Tag color="red">失败</Tag>;
              },
            },
            { title: '错误信息', dataIndex: 'error_message', width: 220, render: (v: string | null) => (v ? <Typography.Text type="danger" ellipsis={{ tooltip: v }} style={{ maxWidth: 200 }}>{v}</Typography.Text> : '—') },
            { title: 'traceId', dataIndex: 'trace_id', width: 220, render: (v: string | null) => (v ? <CopyableText text={v} label=" traceId" /> : '—') },
          ]}
        />
      )}
    </div>
  );
}
