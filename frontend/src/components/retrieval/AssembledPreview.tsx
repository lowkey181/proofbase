import { Space, Table, Tag, Typography } from 'antd';
import type { AssembledItem } from '@/api/types';
import { JsonBlock } from '@/components/common/JsonBlock';
import { truncateText } from '@/utils/format';

export interface AssembledPreviewProps {
  assembled: AssembledItem[];
  dropped: Array<Record<string, unknown>>;
  totalTokens: number;
}

/** F-SRC-05: context that actually enters the prompt — citation numbers, content, source, truncation and drops. */
export function AssembledPreview({ assembled, dropped, totalTokens }: AssembledPreviewProps) {
  return (
    <div>
      <Space size={12} wrap style={{ marginBottom: 8 }}>
        <Typography.Text>进入上下文的证据块：{assembled.length} 个</Typography.Text>
        <Typography.Text>上下文 Token：{totalTokens}</Typography.Text>
        <Typography.Text type="secondary">被去重或截断的候选：{dropped.length} 条</Typography.Text>
      </Space>
      {assembled.length === 0 ? (
        <Typography.Text type="secondary">没有证据块进入上下文（召回为空或全部被过滤）。</Typography.Text>
      ) : (
        <Space direction="vertical" size={8} style={{ width: '100%' }}>
          {assembled.map((item) => (
            <div key={item.chunkId} style={{ padding: 8, borderRadius: 6, background: 'rgba(128,128,128,0.07)' }} data-testid={`assembled-item-${item.citationNo}`}>
              <Space size={6} wrap>
                <Tag color="blue">[{item.citationNo}]</Tag>
                <Typography.Text strong>{item.title || item.docId}</Typography.Text>
                <Typography.Text type="secondary">{item.sectionPath || '无章节'}</Typography.Text>
                {item.pageNo !== null ? <Typography.Text type="secondary">第 {item.pageNo} 页</Typography.Text> : null}
                <Tag>score {Number(item.score).toFixed(4)}</Tag>
                {item.exactMatch ? <Tag color="gold">精确匹配</Tag> : null}
                {item.truncated ? <Tag color="orange">已截断</Tag> : null}
              </Space>
              <Typography.Paragraph style={{ margin: '6px 0 0', whiteSpace: 'pre-wrap' }} ellipsis={{ rows: 3, expandable: true, symbol: '展开' }}>
                {item.content}
              </Typography.Paragraph>
              <Typography.Text type="secondary" className="mono" style={{ fontSize: 11 }}>
                chunkId: {item.chunkId}
                {item.parentChunkId ? ` · 父块 ${item.parentChunkId}` : ''}
                {item.matchedChunkId && item.matchedChunkId !== item.chunkId ? ` · 命中子块 ${item.matchedChunkId}` : ''}
              </Typography.Text>
            </div>
          ))}
        </Space>
      )}
      {dropped.length > 0 ? (
        <div style={{ marginTop: 12 }}>
          <Typography.Title level={5}>被去重 / 截断的候选</Typography.Title>
          <Table
            size="small"
            rowKey={(r, i) => String(r.chunkId ?? i)}
            pagination={false}
            dataSource={dropped}
            scroll={{ x: 600, y: 220 }}
            columns={[
              { title: 'chunkId', dataIndex: 'chunkId', width: 220, render: (v: unknown) => <span className="mono" style={{ fontSize: 11 }}>{String(v ?? '—')}</span> },
              { title: '原因', dataIndex: 'reason', width: 200, render: (v: unknown) => <Tag color="orange">{truncateText(String(v ?? 'dropped'), 30)}</Tag> },
              { title: '详情', key: 'detail', render: (_, r) => <JsonBlock value={r} maxHeight={120} /> },
            ]}
          />
        </div>
      ) : null}
    </div>
  );
}
