import { useMemo, useState, type ReactNode } from 'react';
import { Button, Checkbox, Popover, Space, Table, Tooltip } from 'antd';
import { SettingOutlined } from '@ant-design/icons';
import type { ColumnsType, TableProps } from 'antd/es/table';

export interface DataTableProps<T extends object> {
  /** Stable key used to persist the user's column visibility settings. */
  tableKey: string;
  columns: ColumnsType<T>;
  dataSource: T[];
  rowKey: TableProps<T>['rowKey'];
  loading?: boolean;
  pagination?: TableProps<T>['pagination'];
  scroll?: { x?: number | string; y?: number | string };
  size?: 'small' | 'middle' | 'large';
  expandable?: TableProps<T>['expandable'];
  rowSelection?: TableProps<T>['rowSelection'];
  rowClassName?: (record: T, index: number) => string;
  onRow?: TableProps<T>['onRow'];
  emptyText?: ReactNode;
  /** Enables virtual scrolling automatically when the page renders more than 200 rows (6.9). */
  virtualThreshold?: number;
  bordered?: boolean;
  footer?: ReactNode;
  title?: ReactNode;
  'data-testid'?: string;
}

function columnKey<T>(column: ColumnsType<T>[number], index: number): string {
  const anyCol = column as { key?: React.Key; dataIndex?: unknown; title?: unknown };
  if (anyCol.key !== undefined && anyCol.key !== null) return String(anyCol.key);
  if (typeof anyCol.dataIndex === 'string' || typeof anyCol.dataIndex === 'number') return String(anyCol.dataIndex);
  if (Array.isArray(anyCol.dataIndex)) return anyCol.dataIndex.join('.');
  if (typeof anyCol.title === 'string') return anyCol.title;
  return `col-${index}`;
}

function readHidden(tableKey: string): string[] {
  try {
    if (typeof localStorage === 'undefined') return [];
    const raw = localStorage.getItem(`kb.table.${tableKey}.hidden`);
    const parsed = raw ? (JSON.parse(raw) as unknown) : [];
    return Array.isArray(parsed) ? parsed.map(String) : [];
  } catch {
    return [];
  }
}

function storeHidden(tableKey: string, hidden: string[]): void {
  try {
    if (typeof localStorage !== 'undefined') localStorage.setItem(`kb.table.${tableKey}.hidden`, JSON.stringify(hidden));
  } catch {
    // 忽略存储异常
  }
}

/**
 * Shared table wrapper (6.3 / 6.9): fixed column settings popover persisted per table, server pagination passed
 * through untouched, and virtual scrolling when a page exceeds 200 rows.
 */
export function DataTable<T extends object>({
  tableKey,
  columns,
  dataSource,
  rowKey,
  loading,
  pagination,
  scroll,
  size = 'small',
  expandable,
  rowSelection,
  rowClassName,
  onRow,
  emptyText,
  virtualThreshold = 200,
  bordered,
  footer,
  title,
  ...rest
}: DataTableProps<T>) {
  const [hidden, setHidden] = useState<string[]>(() => readHidden(tableKey));
  const keyed = useMemo(
    () => columns.map((col, index) => ({ col, key: columnKey(col, index) })),
    [columns],
  );
  const visibleColumns = useMemo(() => {
    const filtered = keyed.filter(({ key }) => !hidden.includes(key)).map(({ col }) => col);
    return filtered.length > 0 ? filtered : keyed.map(({ col }) => col);
  }, [keyed, hidden]);

  const toggle = (key: string, checked: boolean) => {
    setHidden((prev) => {
      const next = checked ? prev.filter((k) => k !== key) : [...prev, key];
      if (keyed.length - next.length < 1) return prev; // 至少保留一列可见
      storeHidden(tableKey, next);
      return next;
    });
  };

  const useVirtual = dataSource.length > virtualThreshold && !pagination && typeof scroll?.y === 'number';
  const virtualScroll = useVirtual
    ? { x: typeof scroll?.x === 'number' ? scroll.x : 1200, y: scroll?.y as number }
    : scroll;

  const settings = (
    <Space direction="vertical" size={4} style={{ maxHeight: 320, overflow: 'auto', minWidth: 180 }}>
      {keyed.map(({ col, key }) => {
        const label = typeof col.title === 'string' ? col.title : key;
        return (
          <Checkbox key={key} checked={!hidden.includes(key)} onChange={(e) => toggle(key, e.target.checked)}>
            {label}
          </Checkbox>
        );
      })}
      <Button
        size="small"
        type="link"
        onClick={() => {
          setHidden([]);
          storeHidden(tableKey, []);
        }}
      >
        重置列
      </Button>
    </Space>
  );

  return (
    <div data-testid={rest['data-testid']}>
      <div style={{ display: 'flex', justifyContent: 'flex-end', alignItems: 'center', gap: 8, marginBottom: 6 }}>
        {title}
        <Tooltip title="列设置">
          <Popover content={settings} trigger="click" placement="bottomRight">
            <Button size="small" icon={<SettingOutlined />} aria-label="列设置">
              列设置
            </Button>
          </Popover>
        </Tooltip>
      </div>
      <Table<T>
        columns={visibleColumns}
        dataSource={dataSource}
        rowKey={rowKey}
        loading={loading}
        pagination={pagination}
        scroll={virtualScroll}
        size={size}
        expandable={expandable}
        rowSelection={rowSelection}
        rowClassName={rowClassName}
        onRow={onRow}
        bordered={bordered}
        footer={footer ? () => footer : undefined}
        locale={emptyText ? { emptyText } : undefined}
        virtual={useVirtual || undefined}
      />
    </div>
  );
}
