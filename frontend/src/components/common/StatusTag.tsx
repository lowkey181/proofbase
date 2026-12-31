import type { ReactNode } from 'react';
import { Tag, Tooltip } from 'antd';

export type StatusColor = 'success' | 'processing' | 'warning' | 'error' | 'default' | 'blue' | 'purple' | 'cyan';

const COLOR_MAP: Record<string, StatusColor> = {
  SUCCEEDED: 'success',
  ACTIVE: 'success',
  VALIDATED: 'success',
  PARSED: 'success',
  BUILT: 'success',
  RESOLVED: 'success',
  APPROVED: 'success',
  OK: 'success',
  CLOSED: 'success',
  RUNNING: 'processing',
  PENDING: 'processing',
  BUILDING: 'processing',
  DRAFT: 'processing',
  CHUNKED: 'processing',
  OPEN: 'warning',
  GRAYING: 'warning',
  PAUSED: 'warning',
  DEGRADED: 'warning',
  REJECTED: 'error',
  FAILED: 'error',
  REJECT: 'error',
  ROLLED_BACK: 'default',
  SUPERSEDED: 'default',
  CANCELLED: 'default',
};

export interface StatusTagProps {
  status: string | null | undefined;
  labels?: Record<string, string>;
  colorMap?: Record<string, StatusColor>;
  icon?: ReactNode;
  tooltip?: string;
}

/** Status tag: colour + text label (colour is never the only status signal, accessibility section 8). */
export function StatusTag({ status, labels, colorMap, icon, tooltip }: StatusTagProps) {
  const key = status ?? 'UNKNOWN';
  const label = labels?.[key] ?? key;
  const color = colorMap?.[key] ?? COLOR_MAP[key] ?? 'default';
  const tag = (
    <Tag color={color === 'default' ? undefined : color} icon={icon} style={{ marginInlineEnd: 0 }}>
      {label}
    </Tag>
  );
  return tooltip ? <Tooltip title={tooltip}>{tag}</Tooltip> : tag;
}
