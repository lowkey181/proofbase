import { useEffect, useMemo, useState } from 'react';
import {
  Alert,
  App,
  Button,
  Card,
  Col,
  Input,
  InputNumber,
  Row,
  Select,
  Space,
  Table,
  Tag,
  Typography,
} from 'antd';
import { DeleteOutlined, PlayCircleOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { useMutation, useQuery } from '@tanstack/react-query';
import { useParams } from 'react-router-dom';
import { ApiError } from '@/api/client';
import { errorMessage } from '@/api/dictionaries';
import { kbApi } from '@/api/endpoints/kb';
import { structuredApi } from '@/api/endpoints/structured';
import { EmptyState } from '@/components/common/EmptyState';
import { ErrorState } from '@/components/common/ErrorState';
import { JsonBlock } from '@/components/common/JsonBlock';
import { PageHeader } from '@/components/common/PageHeader';
import { formatNumber } from '@/utils/format';
import { queryKeys } from '@/utils/queryKeys';
import type {
  StructuredFilterSpec,
  StructuredMetricSpec,
  StructuredQueryResponse,
} from '@/api/types';

const FN_OPTIONS: Array<{ value: StructuredMetricSpec['fn']; label: string }> = [
  { value: 'COUNT', label: 'COUNT 计数' },
  { value: 'SUM', label: 'SUM 求和' },
  { value: 'AVG', label: 'AVG 平均' },
  { value: 'MAX', label: 'MAX 最大' },
  { value: 'MIN', label: 'MIN 最小' },
  { value: 'YOY', label: 'YOY 同比' },
];

const OP_OPTIONS: Array<{ value: StructuredFilterSpec['op']; label: string }> = [
  { value: 'EQ', label: '= 等于' },
  { value: 'NE', label: '≠ 不等于' },
  { value: 'GT', label: '> 大于' },
  { value: 'GTE', label: '≥ 大于等于' },
  { value: 'LT', label: '< 小于' },
  { value: 'LTE', label: '≤ 小于等于' },
  { value: 'CONTAINS', label: '包含' },
];

/** Structured query console (D-15): whitelisted metrics / dimensions / filters over CSV/Excel tables. */
export default function StructuredQueryPage() {
  const { kbId = '' } = useParams();
  const { message } = App.useApp();
  const [tableId, setTableId] = useState<string | undefined>();
  const [metrics, setMetrics] = useState<StructuredMetricSpec[]>([{ fn: 'COUNT', column: '' }]);
  const [dimensions, setDimensions] = useState<string[]>([]);
  const [filters, setFilters] = useState<StructuredFilterSpec[]>([]);
  const [limit, setLimit] = useState(100);
  const [result, setResult] = useState<StructuredQueryResponse | null>(null);

  const { data: kb } = useQuery({ queryKey: queryKeys.kb(kbId), queryFn: () => kbApi.get(kbId), enabled: Boolean(kbId) });
  const tablesQuery = useQuery({
    queryKey: queryKeys.structuredTables(kbId),
    queryFn: () => structuredApi.tables(kbId),
    enabled: Boolean(kbId),
  });
  const tables = useMemo(() => tablesQuery.data ?? [], [tablesQuery.data]);
  const selectedTable = useMemo(() => tables.find((t) => t.id === tableId) ?? tables[0], [tables, tableId]);
  const columns = selectedTable?.columns ?? [];
  const columnOptions = useMemo(() => columns.map((c) => ({ value: c, label: c })), [columns]);

  useEffect(() => {
    if (selectedTable && !tableId) {
      setTableId(selectedTable.id);
    }
  }, [selectedTable, tableId]);

  // 拿到表/列清单后，默认把第一个指标设成真实存在的列。
  useEffect(() => {
    if (!selectedTable || selectedTable.columns.length === 0) return;
    setMetrics((prev) => {
      if (prev.length === 1 && !prev[0].column) {
        return [{ ...prev[0], column: selectedTable.columns[0] }];
      }
      return prev;
    });
  }, [selectedTable]);

  const runMutation = useMutation({
    mutationFn: () => {
      const validMetrics = metrics.filter((m) => m.column && m.fn);
      if (!selectedTable) throw new Error('请选择数据表');
      if (validMetrics.length === 0) throw new Error('请至少配置一个指标并选择列');
      return structuredApi.query({
        kbId,
        tableId: selectedTable.id,
        metrics: validMetrics,
        dimensions,
        filters: filters.filter((f) => f.column && f.op && String(f.value ?? '') !== ''),
        limit,
      });
    },
    onSuccess: (res) => {
      setResult(res);
      void message.success(`查询完成，返回 ${res.rows.length} 行${res.limited ? '（已按上限截断）' : ''}`);
    },
    onError: (err: ApiError | Error) => void message.error(err instanceof ApiError ? errorMessage(err.code, err.message) : err.message || '查询失败'),
  });

  const resultColumns = useMemo(() => {
    if (!result) return [];
    const keys = new Set<string>();
    if (result.columns) result.columns.forEach((c) => keys.add(c));
    result.rows.slice(0, 20).forEach((r) => Object.keys(r).forEach((k) => keys.add(k)));
    return Array.from(keys).map((key) => ({
      title: key,
      dataIndex: key,
      key,
      render: (v: unknown) => (v === null || v === undefined ? '—' : typeof v === 'object' ? JSON.stringify(v) : String(v)),
    }));
  }, [result]);

  const updateMetric = (index: number, patch: Partial<StructuredMetricSpec>) =>
    setMetrics((prev) => prev.map((m, i) => (i === index ? { ...m, ...patch } : m)));
  const updateFilter = (index: number, patch: Partial<StructuredFilterSpec>) =>
    setFilters((prev) => prev.map((f, i) => (i === index ? { ...f, ...patch } : f)));

  return (
    <div>
      <PageHeader
        title={`结构化查询${kb ? ` · ${kb.name}` : ''}`}
        description="对 CSV / Excel 解析出的结构化表执行白名单指标、维度与过滤查询（POST /api/structured-query，禁止原始 SQL）。"
        breadcrumb={[{ title: '知识空间', to: '/kbs' }, { title: kb?.name || kbId, to: `/kbs/${kbId}/documents` }, { title: '结构化查询' }]}
        extra={
          <Button icon={<ReloadOutlined />} onClick={() => void tablesQuery.refetch()}>
            刷新表列表
          </Button>
        }
      />

      {tablesQuery.isLoading ? (
        <Typography.Text>加载结构化表…</Typography.Text>
      ) : tablesQuery.error ? (
        <ErrorState error={tablesQuery.error} onRetry={() => void tablesQuery.refetch()} />
      ) : tables.length === 0 ? (
        <EmptyState
          title="当前知识空间没有可查询的结构化表"
          description="上传 CSV / Excel 文档并完成构建后，解析出的活动版本表格会出现在这里。"
        />
      ) : (
        <Space direction="vertical" size={12} style={{ width: '100%' }}>
          <Card size="small" title="选择数据表">
            <Space wrap>
              <Select
                style={{ width: 420 }}
                value={selectedTable?.id}
                onChange={(v) => {
                  setTableId(v);
                  setMetrics([{ fn: 'COUNT', column: '' }]);
                  setDimensions([]);
                  setFilters([]);
                  setResult(null);
                }}
                options={tables.map((t) => ({
                  value: t.id,
                  label: `${t.sheetName || 'Sheet'} · ${t.documentId.slice(0, 8)}… · ${t.rowCount} 行 · ${t.columns.length} 列`,
                }))}
                aria-label="选择结构化表"
              />
              {selectedTable ? (
                <>
                  <Tag>{selectedTable.rowCount} 行</Tag>
                  {selectedTable.unit ? <Tag>单位：{selectedTable.unit}</Tag> : null}
                </>
              ) : null}
            </Space>
            {selectedTable ? (
              <div style={{ marginTop: 8 }}>
                <Typography.Text type="secondary">可用列：</Typography.Text>
                <Space wrap size={4}>
                  {selectedTable.columns.map((c) => (
                    <Tag key={c}>{c}</Tag>
                  ))}
                </Space>
              </div>
            ) : null}
          </Card>

          <Card size="small" title="指标（metrics）">
            <Space direction="vertical" size={8} style={{ width: '100%' }}>
              {metrics.map((m, index) => (
                <Space key={index} wrap>
                  <Select
                    style={{ width: 150 }}
                    value={m.fn}
                    options={FN_OPTIONS}
                    onChange={(v) => updateMetric(index, { fn: v })}
                    aria-label="聚合函数"
                  />
                  <Select
                    style={{ width: 200 }}
                    allowClear
                    showSearch
                    placeholder="列"
                    value={m.column || undefined}
                    options={columnOptions}
                    onChange={(v) => updateMetric(index, { column: v ?? '' })}
                    aria-label="指标列"
                  />
                  <Input
                    style={{ width: 150 }}
                    placeholder="别名（可选）"
                    value={m.alias ?? ''}
                    onChange={(e) => updateMetric(index, { alias: e.target.value || undefined })}
                  />
                  <Button
                    danger
                    icon={<DeleteOutlined />}
                    disabled={metrics.length <= 1}
                    onClick={() => setMetrics((prev) => prev.filter((_, i) => i !== index))}
                  />
                </Space>
              ))}
              <Button icon={<PlusOutlined />} onClick={() => setMetrics((prev) => [...prev, { fn: 'SUM', column: '' }])}>
                添加指标
              </Button>
              <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                COUNT 统计任意列的非空行数；SUM / AVG / YOY 仅支持数值列；MAX / MIN 对文本列按字典序取值。对文本列使用数值聚合会被后端拒绝并提示原因。
              </Typography.Text>
            </Space>
          </Card>

          <Card size="small" title="维度（dimensions）">
            <Select
              mode="multiple"
              style={{ width: '100%' }}
              placeholder="按哪些列分组（可多选，留空表示不分组）"
              value={dimensions}
              options={columnOptions}
              onChange={setDimensions}
              aria-label="分组维度"
            />
          </Card>

          <Card size="small" title="过滤条件（filters）">
            <Space direction="vertical" size={8} style={{ width: '100%' }}>
              {filters.length === 0 ? <Typography.Text type="secondary">未设置过滤条件</Typography.Text> : null}
              {filters.map((f, index) => (
                <Space key={index} wrap>
                  <Select
                    style={{ width: 200 }}
                    showSearch
                    placeholder="列"
                    value={f.column || undefined}
                    options={columnOptions}
                    onChange={(v) => updateFilter(index, { column: v })}
                    aria-label="过滤列"
                  />
                  <Select
                    style={{ width: 150 }}
                    value={f.op}
                    options={OP_OPTIONS}
                    onChange={(v) => updateFilter(index, { op: v })}
                    aria-label="过滤操作符"
                  />
                  <Input
                    style={{ width: 220 }}
                    placeholder="值"
                    value={String(f.value ?? '')}
                    onChange={(e) => updateFilter(index, { value: e.target.value })}
                    aria-label="过滤值"
                  />
                  <Button danger icon={<DeleteOutlined />} onClick={() => setFilters((prev) => prev.filter((_, i) => i !== index))} />
                </Space>
              ))}
              <Button icon={<PlusOutlined />} onClick={() => setFilters((prev) => [...prev, { column: '', op: 'EQ', value: '' }])}>
                添加过滤条件
              </Button>
            </Space>
          </Card>

          <Card size="small">
            <Space wrap>
              <span>返回行数上限</span>
              <InputNumber min={1} max={1000} value={limit} onChange={(v) => setLimit(v ?? 100)} />
              <Button
                type="primary"
                icon={<PlayCircleOutlined />}
                loading={runMutation.isPending}
                disabled={!selectedTable}
                onClick={() => runMutation.mutate()}
                data-testid="structured-run"
              >
                执行查询
              </Button>
              {result ? <Typography.Text type="secondary">返回 {formatNumber(result.rows.length)} 行 · 表 {result.sheetName || result.tableId}</Typography.Text> : null}
            </Space>
          </Card>

          {runMutation.error ? (
            <ErrorState error={runMutation.error} title="结构化查询失败" onRetry={() => runMutation.mutate()} />
          ) : null}

          {result ? (
            <Card
              size="small"
              title={`查询结果（${result.rows.length} 行）`}
              extra={result.limited ? <Alert type="warning" showIcon message="结果已按上限截断，请增加过滤条件或缩小维度" /> : null}
            >
              <Table
                size="small"
                rowKey={(_, index) => String(index)}
                dataSource={result.rows}
                columns={resultColumns}
                pagination={{ pageSize: 20, showSizeChanger: true, showTotal: (t) => `共 ${t} 行` }}
                scroll={{ x: Math.max(600, resultColumns.length * 140) }}
                locale={{ emptyText: '查询无结果' }}
              />
              <Row gutter={12} style={{ marginTop: 8 }}>
                <Col span={24}>
                  <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                    原始响应（含 tableId / 单位 / 截断标记）：
                  </Typography.Text>
                  <JsonBlock value={result} maxHeight={180} />
                </Col>
              </Row>
            </Card>
          ) : null}
        </Space>
      )}
    </div>
  );
}
