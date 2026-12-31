import { Button, Descriptions, Drawer, Space, Tag, Typography } from 'antd';
import { FileSearchOutlined } from '@ant-design/icons';
import type { Citation } from '@/api/types';
import { CopyableText } from '@/components/common/CopyableText';
import { RawText } from '@/components/common/JsonBlock';

export interface EvidenceDrawerProps {
  citation: Citation | null;
  onClose: () => void;
  onLocate?: (citation: Citation) => void;
}

/** Evidence panel (F-CHAT-03 / F-CHAT-04): quote, score/section metadata and a jump to the raw text view. */
export function EvidenceDrawer({ citation, onClose, onLocate }: EvidenceDrawerProps) {
  return (
    <Drawer
      open={citation !== null}
      onClose={onClose}
      width={480}
      title={citation ? `证据 [${citation.index}]` : '证据'}
      extra={
        citation && onLocate ? (
          <Button type="primary" size="small" icon={<FileSearchOutlined />} onClick={() => onLocate(citation)}>
            查看原文
          </Button>
        ) : null
      }
    >
      {citation ? (
        <Space direction="vertical" size={12} style={{ width: '100%' }}>
          <Space size={6} wrap>
            <Tag color="blue">引用编号 [{citation.index}]</Tag>
            {citation.pageNo !== null ? <Tag>第 {citation.pageNo} 页</Tag> : null}
            {citation.sectionPath ? <Tag>{citation.sectionPath}</Tag> : null}
          </Space>
          <Descriptions size="small" column={1} bordered>
            <Descriptions.Item label="文档标题">{citation.title || '—'}</Descriptions.Item>
            <Descriptions.Item label="章节路径">{citation.sectionPath || '—'}</Descriptions.Item>
            <Descriptions.Item label="页码">{citation.pageNo ?? '—'}</Descriptions.Item>
            <Descriptions.Item label="chunkId">
              <CopyableText text={citation.chunkId} label=" chunkId" />
            </Descriptions.Item>
            <Descriptions.Item label="docId">
              <CopyableText text={citation.docId} label=" docId" />
            </Descriptions.Item>
          </Descriptions>
          <div>
            <Typography.Title level={5}>原文片段（quote）</Typography.Title>
            <RawText text={citation.quote || '（后端未返回 quote）'} maxHeight={260} />
          </div>
          <Typography.Paragraph type="secondary" style={{ fontSize: 12 }}>
            后端 citation 事件字段为 index / chunkId / docId / title / pageNo / sectionPath / quote，不含 score；证据得分可在检索调试台或 Trace 回放中查看（assembled[].score）。
          </Typography.Paragraph>
        </Space>
      ) : null}
    </Drawer>
  );
}
