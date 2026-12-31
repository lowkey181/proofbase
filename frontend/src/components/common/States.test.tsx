import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { ApiError } from '@/api/client';
import { ErrorState } from './ErrorState';
import { EmptyState } from './EmptyState';
import { MetricCard } from './MetricCard';
import { evaluateMetric, type MetricDefinition } from '@/api/endpoints/metrics';
import { ForbiddenPage } from '@/components/layout/AppLayout';
import { MemoryRouter } from 'react-router-dom';
import { usePermission } from '@/hooks/usePermission';
import { useSessionStore } from '@/stores/session';

describe('ErrorState', () => {
  it('shows the error code, dictionary message, copyable traceId and retry action', () => {
    const onRetry = vi.fn();
    const error = new ApiError('BUILD_LOCKED', 'raw backend text', 409, 'trace-abc');
    render(<ErrorState error={error} onRetry={onRetry} />);
    expect(screen.getByText(/BUILD_LOCKED/)).toBeInTheDocument();
    expect(screen.getByText('该知识空间已有构建进行中')).toBeInTheDocument();
    expect(screen.getByText('trace-abc')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重试/ }));
    expect(onRetry).toHaveBeenCalledTimes(1);
  });
});

describe('EmptyState', () => {
  it('renders the reason and the next action', () => {
    const onClick = vi.fn();
    render(<EmptyState title="还没有文档" description="上传后开始解析" action={<button onClick={onClick}>上传文档</button>} />);
    expect(screen.getByText('还没有文档')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '上传文档' }));
    expect(onClick).toHaveBeenCalledTimes(1);
  });
});

describe('MetricCard', () => {
  const def: MetricDefinition = {
    key: 'index_lag_seconds',
    promName: 'index_lag_seconds',
    label: '索引写入延迟',
    unit: 's',
    group: 'index',
    kind: 'gauge',
    threshold: 300,
    direction: 'gt',
    description: 'now − last write',
  };

  it('renders alert state with text label and threshold, not colour alone', () => {
    const card = evaluateMetric(def, 420);
    render(<MetricCard card={card} />);
    expect(screen.getByText('越限')).toBeInTheDocument();
    expect(screen.getByText('阈值 > 300')).toBeInTheDocument();
    expect(screen.getByTestId('metric-card-index_lag_seconds')).toHaveAttribute('data-status', 'alert');
    // 单位只渲染一次（不能出现 "s s"）
    const valueEl = screen.getByTestId('metric-card-index_lag_seconds').querySelector('.metric-card-value');
    expect(valueEl?.textContent?.match(/s/g)?.length).toBe(1);
  });

  it('humanizes long second values without a trailing unit', () => {
    const card = evaluateMetric(def, 9578.85);
    const { container } = render(<MetricCard card={card} />);
    expect(container.textContent).toContain('2h 39m');
    expect(container.textContent).not.toContain('9578.85 s');
  });

  it('renders ok state and no-data state', () => {
    const ok = evaluateMetric(def, 12);
    const { rerender } = render(<MetricCard card={ok} />);
    expect(screen.getByText('正常')).toBeInTheDocument();
    rerender(<MetricCard card={evaluateMetric(def, undefined)} />);
    expect(screen.getByText('无数据')).toBeInTheDocument();
  });
});

function CapabilityProbe() {
  const canWrite = usePermission('ops:write');
  return canWrite ? <button>重投死信</button> : <span>只读用户</span>;
}

describe('permission-driven UI', () => {
  it('hides elements the capability set does not cover', () => {
    useSessionStore.getState().login({ userId: 'carol', roles: ['viewer'] });
    const { rerender } = render(<CapabilityProbe />);
    expect(screen.queryByRole('button', { name: '重投死信' })).toBeNull();
    expect(screen.getByText('只读用户')).toBeInTheDocument();
    useSessionStore.getState().login({ userId: 'alice', roles: ['admin'] });
    rerender(<CapabilityProbe />);
    expect(screen.getByRole('button', { name: '重投死信' })).toBeInTheDocument();
    useSessionStore.getState().logout();
  });

  it('renders a 403 page with the missing capability label', () => {
    render(
      <MemoryRouter>
        <ForbiddenPage capability="ops:write" />
      </MemoryRouter>,
    );
    expect(screen.getByText('403 无权访问')).toBeInTheDocument();
    expect(screen.getByText(/运营操作/)).toBeInTheDocument();
  });
});
