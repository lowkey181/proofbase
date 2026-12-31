import type { ReactNode } from 'react';
import { Breadcrumb, Space, Typography } from 'antd';
import { Link } from 'react-router-dom';

export interface Crumb {
  title: string;
  to?: string;
}

export interface PageHeaderProps {
  title: string;
  description?: ReactNode;
  breadcrumb?: Crumb[];
  extra?: ReactNode;
  tags?: ReactNode;
}

/** Unified page header (F-APP-09): breadcrumb, title, description and a right-hand action slot. */
export function PageHeader({ title, description, breadcrumb, extra, tags }: PageHeaderProps) {
  return (
    <div className="page-header">
      <div>
        {breadcrumb && breadcrumb.length > 0 ? (
          <Breadcrumb
            items={breadcrumb.map((item) => ({
              title: item.to ? <Link to={item.to}>{item.title}</Link> : item.title,
            }))}
          />
        ) : null}
        <Space align="center" size={8} wrap>
          <Typography.Title level={4} style={{ margin: 0 }}>
            {title}
          </Typography.Title>
          {tags}
        </Space>
        {description ? <div className="page-header-desc">{description}</div> : null}
      </div>
      {extra ? <Space wrap>{extra}</Space> : null}
    </div>
  );
}
