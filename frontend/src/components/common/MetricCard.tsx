import type { ReactNode } from 'react';
import { Card, Tooltip, Typography } from 'antd';
import { ExclamationCircleOutlined } from '@ant-design/icons';
import type { MetricCardView } from '@/api/endpoints/metrics';

/** Formats a metric value into text + unit suffix without duplicating the unit in callers. */
export function formatMetricDisplay(value: number | undefined, unit: string): { text: string; suffix: string } {
  if (value === undefined || Number.isNaN(value)) return { text: '—', suffix: '' };
  if (unit === 's') {
    if (value < 1) return { text: (value * 1000).toFixed(1), suffix: 'ms' };
    if (value < 60) return { text: value.toFixed(2), suffix: 's' };
    const totalSeconds = Math.round(value);
    const hours = Math.floor(totalSeconds / 3600);
    const minutes = Math.floor((totalSeconds % 3600) / 60);
    const seconds = totalSeconds % 60;
    return { text: hours > 0 ? `${hours}h ${minutes}m` : `${minutes}m ${seconds}s`, suffix: '' };
  }
  if (unit === '') {
    return { text: `${value.toFixed(4)} (${(value * 100).toFixed(1)}%)`, suffix: '' };
  }
  return { text: Number.isInteger(value) ? String(value) : value.toFixed(2), suffix: unit };
}

function thresholdText(card: MetricCardView): string {
  const op = card.direction === 'gt' ? '>' : '<';
  return `阈值 ${op} ${card.threshold}`;
}

export interface MetricCardProps {
  card: MetricCardView;
  onClick?: () => void;
}

/** O-01/O-02 metric card: value, threshold and status colour + explicit status text. */
export function MetricCard({ card, onClick }: MetricCardProps) {
  const statusLabel = card.status === 'alert' ? '越限' : card.status === 'ok' ? '正常' : '无数据';
  const borderColor =
    card.status === 'alert' ? '#ff4d4f' : card.status === 'ok' ? undefined : 'rgba(128,128,128,0.35)';
  return (
    <Tooltip title={card.description}>
      <Card
        size="small"
        hoverable={Boolean(onClick)}
        onClick={onClick}
        className={`metric-card ${card.status}`}
        style={{ borderColor }}
        data-testid={`metric-card-${card.key}`}
        data-status={card.status}
      >
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          {card.label}
        </Typography.Text>
        <div className="metric-card-value" style={{ color: card.status === 'alert' ? '#ff4d4f' : undefined }}>
          {(() => {
            const display = formatMetricDisplay(card.value, card.unit);
            return (
              <>
                {display.text}
                {display.suffix ? <span className="metric-card-unit">{display.suffix}</span> : null}
              </>
            );
          })()}
        </div>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginTop: 4 }}>
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            {thresholdText(card)}
          </Typography.Text>
          <Typography.Text
            style={{ fontSize: 12, color: card.status === 'alert' ? '#ff4d4f' : undefined, fontWeight: card.status === 'alert' ? 600 : 400 }}
          >
            {card.status === 'alert' ? <ExclamationCircleOutlined style={{ marginRight: 4 }} /> : null}
            {statusLabel}
          </Typography.Text>
        </div>
      </Card>
    </Tooltip>
  );
}

export function MetricGrid({ cards, onSelect, columns = 4 }: { cards: MetricCardView[]; onSelect?: (card: MetricCardView) => void; columns?: number }) {
  return (
    <div style={{ display: 'grid', gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))`, gap: 12 }}>
      {cards.map((card) => (
        <MetricCard key={card.key} card={card} onClick={onSelect ? () => onSelect(card) : undefined} />
      ))}
    </div>
  );
}

export function MetricStatusLegend({ children }: { children?: ReactNode }) {
  return <Typography.Text type="secondary">{children}</Typography.Text>;
}
