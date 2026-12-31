import { Button, Select, Space, Tag, Input, Typography } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import type { AclEntry, Permission, PrincipalType } from '@/api/types';

const PERMISSION_OPTIONS: Array<{ value: Permission; label: string }> = [
  { value: 'READ', label: 'READ（只读）' },
  { value: 'WRITE', label: 'WRITE（读写）' },
  { value: 'ADMIN', label: 'ADMIN（管理）' },
];

const PRINCIPAL_OPTIONS: Array<{ value: PrincipalType; label: string }> = [
  { value: 'USER', label: '用户' },
  { value: 'ROLE', label: '角色' },
];

export interface AclEditorProps {
  value?: AclEntry[];
  onChange?: (next: AclEntry[]) => void;
  ownerId?: string;
  disabled?: boolean;
}

/**
 * ACL editor used by KB and document permission forms (F-KB-03, F-DOC-06). Entries mirror the backend ACL
 * structure { principalType, principalId, permission }; the owner's ADMIN entry is displayed read-only because the
 * backend always materialises it.
 */
export function AclEditor({ value = [], onChange = () => undefined, ownerId, disabled }: AclEditorProps) {
  const editable = value.filter((e) => !(ownerId && e.principalType === 'USER' && e.principalId === ownerId && e.permission === 'ADMIN'));

  const update = (index: number, patch: Partial<AclEntry>) => {
    onChange(editable.map((entry, i) => (i === index ? { ...entry, ...patch } : entry)));
  };
  const remove = (index: number) => onChange(editable.filter((_, i) => i !== index));
  const add = () => onChange([...editable, { principalType: 'USER', principalId: '', permission: 'READ' }]);

  return (
    <Space direction="vertical" style={{ width: '100%' }} size={8}>
      {ownerId ? (
        <Space size={8}>
          <Tag color="gold">所有者</Tag>
          <Typography.Text>{ownerId}</Typography.Text>
          <Tag color="blue">ADMIN</Tag>
        </Space>
      ) : null}
      {editable.map((entry, index) => (
        <Space key={index} size={6} wrap>
          <Select
            style={{ width: 92 }}
            value={entry.principalType}
            options={PRINCIPAL_OPTIONS}
            disabled={disabled}
            aria-label="主体类型"
            onChange={(v) => update(index, { principalType: v })}
          />
          <Input
            style={{ width: 160 }}
            placeholder={entry.principalType === 'ROLE' ? '角色名，如 editor' : '用户标识，如 bob'}
            value={entry.principalId}
            disabled={disabled}
            aria-label="主体标识"
            onChange={(e) => update(index, { principalId: e.target.value })}
          />
          <Select
            style={{ width: 150 }}
            value={entry.permission}
            options={PERMISSION_OPTIONS}
            disabled={disabled}
            aria-label="权限"
            onChange={(v) => update(index, { permission: v })}
          />
          <Button
            danger
            type="text"
            icon={<DeleteOutlined />}
            aria-label="移除成员"
            disabled={disabled}
            onClick={() => remove(index)}
          />
        </Space>
      ))}
      <Button type="dashed" icon={<PlusOutlined />} onClick={add} disabled={disabled} size="small">
        添加成员或角色
      </Button>
    </Space>
  );
}

/** Validates an ACL list before submitting: principal ids must be non-empty and unique per principal key. */
export function validateAcl(entries: AclEntry[]): string | null {
  const seen = new Set<string>();
  for (const entry of entries) {
    const id = entry.principalId.trim();
    if (!id) return '成员标识不能为空';
    const key = `${entry.principalType}:${id}`;
    if (seen.has(key)) return `重复的成员/角色：${key}`;
    seen.add(key);
  }
  return null;
}

export function normalizeAcl(entries: AclEntry[]): AclEntry[] {
  return entries
    .map((e) => ({ ...e, principalId: e.principalId.trim() }))
    .filter((e) => e.principalId.length > 0);
}
