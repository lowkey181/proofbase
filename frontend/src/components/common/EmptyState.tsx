import type { ReactNode } from 'react';
import { Empty } from 'antd';

export interface EmptyStateProps {
  title: string;
  description?: ReactNode;
  action?: ReactNode;
}

/** Empty state (6.4): explains why the area is empty and offers the next action. */
export function EmptyState({ title, description, action }: EmptyStateProps) {
  return (
    <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={<span>{title}</span>}>
      {description ? <div style={{ marginBottom: 12, opacity: 0.7 }}>{description}</div> : null}
      {action}
    </Empty>
  );
}
