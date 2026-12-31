import { Badge, Button, List, Popover, Typography } from 'antd';
import { BellOutlined, ExclamationCircleOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import { metricsApi } from '@/api/endpoints/metrics';
import { queryKeys } from '@/utils/queryKeys';

function formatValue(value: number | undefined, unit: string): string {
  if (value === undefined || Number.isNaN(value)) return '无数据';
  if (unit === 's') return value < 1 ? `${(value * 1000).toFixed(1)} ms` : `${value.toFixed(2)} s`;
  return value.toFixed(4);
}

/** Alert bell (F-APP-06): count of metrics above their configured threshold; clicking an item opens the dashboard. */
export function AlertBell() {
  const navigate = useNavigate();
  const { data } = useQuery({
    queryKey: queryKeys.metrics(),
    queryFn: () => metricsApi.snapshot(),
    refetchInterval: 30_000,
    staleTime: 10_000,
  });
  const alerts = data?.alerts ?? [];
  const content = (
    <div style={{ width: 340, maxHeight: 360, overflow: 'auto' }}>
      {alerts.length === 0 ? (
        <Typography.Text type="secondary">当前没有越限指标</Typography.Text>
      ) : (
        <List
          size="small"
          dataSource={alerts}
          renderItem={(item) => (
            <List.Item
              style={{ cursor: 'pointer' }}
              onClick={() => navigate(`/ops?focus=${encodeURIComponent(item.key)}`)}
            >
              <List.Item.Meta
                avatar={<ExclamationCircleOutlined style={{ color: '#ff4d4f' }} />}
                title={item.label}
                description={`当前 ${formatValue(item.value, item.unit)}${item.unit === 's' ? '' : item.unit}，阈值 ${
                  item.direction === 'gt' ? '>' : '<'
                } ${item.threshold}`}
              />
            </List.Item>
          )}
        />
      )}
      <div style={{ marginTop: 8, textAlign: 'right' }}>
        <Button type="link" size="small" onClick={() => navigate('/ops')}>
          打开运营看板
        </Button>
      </div>
    </div>
  );
  return (
    <Popover content={content} title="告警" trigger="click" placement="bottomRight">
      <Badge count={alerts.length} size="small" offset={[-2, 4]} data-testid="alert-bell-badge">
        <Button type="text" aria-label={`告警铃铛，当前 ${alerts.length} 项越限`} icon={<BellOutlined />} />
      </Badge>
    </Popover>
  );
}
