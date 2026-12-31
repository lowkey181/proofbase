import { Button, Descriptions, Drawer, Space, Tag, Typography } from 'antd';
import { useQuery } from '@tanstack/react-query';
import type { Chunk } from '@/api/types';
import { chunksApi } from '@/api/endpoints/chunks';
import { useAppStore } from '@/stores/app';
import { formatDateTime } from '@/utils/format';
import { queryKeys } from '@/utils/queryKeys';
import { JsonBlock, RawText } from '@/components/common/JsonBlock';

export interface ChunkMetaDrawerProps {
  chunk: Chunk | null;
  onClose: () => void;
  onLocate?: (chunk: Chunk) => void;
}

/** Chunk metadata drawer (F-CHK-02): full metadata JSON, content preview and session-local hit statistics. */
export function ChunkMetaDrawer({ chunk, onClose, onLocate }: ChunkMetaDrawerProps) {
  const hits = useAppStore((s) => (chunk ? s.chunkHits[chunk.id] || 0 : 0));
  const detailQuery = useQuery({
    queryKey: queryKeys.chunkDetail(chunk?.id || 'none'),
    queryFn: () => chunksApi.get(chunk!.id),
    enabled: chunk !== null,
    staleTime: 30_000,
  });
  const statsQuery = useQuery({
    queryKey: queryKeys.chunkStats(chunk?.id || 'none'),
    queryFn: () => chunksApi.stats(chunk!.id),
    enabled: chunk !== null,
    staleTime: 30_000,
  });
  const fullChunk = detailQuery.data?.chunk ?? chunk;
  const stats = statsQuery.data;
  return (
    <Drawer
      open={chunk !== null}
      onClose={onClose}
      width={560}
      title={chunk ? `切片元数据 #${chunk.ordinal}` : '切片元数据'}
      extra={
        chunk && onLocate ? (
          <Button type="primary" size="small" onClick={() => onLocate(chunk)}>
            查看原文
          </Button>
        ) : null
      }
    >
      {chunk ? (
        <Space direction="vertical" size={12} style={{ width: '100%' }}>
          <Descriptions size="small" column={2} bordered>
            <Descriptions.Item label="chunkId" span={2}>
              <Typography.Text className="mono">{chunk.id}</Typography.Text>
            </Descriptions.Item>
            {detailQuery.data?.document ? (
              <Descriptions.Item label="所属文档" span={2}>
                {detailQuery.data.document.title}
                <Typography.Text type="secondary" style={{ marginLeft: 6, fontSize: 12 }}>
                  {detailQuery.data.document.sourceName || detailQuery.data.document.id}
                </Typography.Text>
              </Descriptions.Item>
            ) : null}
            <Descriptions.Item label="文档版本">{chunk.docVersion ?? '—'}</Descriptions.Item>
            <Descriptions.Item label="序号">{chunk.ordinal}</Descriptions.Item>
            <Descriptions.Item label="章节路径" span={2}>
              {chunk.sectionPath || '—'}
            </Descriptions.Item>
            <Descriptions.Item label="页码">{chunk.pageNo ?? '—'}</Descriptions.Item>
            <Descriptions.Item label="Token 数">{chunk.tokenCount}</Descriptions.Item>
            <Descriptions.Item label="策略">
              {chunk.strategyName || '—'}
            </Descriptions.Item>
            <Descriptions.Item label="策略版本">{chunk.strategyVersion || '—'}</Descriptions.Item>
            <Descriptions.Item label="Embedding 模型">{chunk.embeddingModel || '—'}</Descriptions.Item>
            <Descriptions.Item label="Embedding 版本">{chunk.embeddingVersion || '—'}</Descriptions.Item>
            <Descriptions.Item label="父块标识" span={2}>
              {chunk.parentChunkId ? <Tag>{chunk.parentChunkId}</Tag> : '—（顶层块）'}
            </Descriptions.Item>
            <Descriptions.Item label="创建时间" span={2}>
              {formatDateTime(chunk.createdAt)}
            </Descriptions.Item>
          </Descriptions>

          <div>
            <Typography.Title level={5}>切片内容</Typography.Title>
            <RawText text={chunk.content} maxHeight={220} />
          </div>

          <div>
            <Typography.Title level={5}>引用统计（GET /api/chunks/&#123;id&#125;/stats）</Typography.Title>
            {statsQuery.isLoading ? (
              <Typography.Text type="secondary">加载引用统计…</Typography.Text>
            ) : statsQuery.error ? (
              <Typography.Text type="danger">引用统计加载失败（不影响查看切片内容）</Typography.Text>
            ) : stats ? (
              <Descriptions size="small" column={2} bordered>
                <Descriptions.Item label="历史被引用次数">{stats.citedCount}</Descriptions.Item>
                <Descriptions.Item label="最近引用时间">{formatDateTime(stats.lastCitedAt)}</Descriptions.Item>
              </Descriptions>
            ) : null}
            <Typography.Paragraph type="secondary" style={{ marginTop: 6, marginBottom: 0, fontSize: 12 }}>
              以上为后端 query_log 中引用该切片的历史统计；当前浏览器会话内该切片出现在检索候选或问答引用中的次数：<b>{hits}</b> 次。
            </Typography.Paragraph>
          </div>

          <div>
            <Typography.Title level={5}>完整元数据 JSON</Typography.Title>
            <JsonBlock value={fullChunk ?? chunk} maxHeight={260} />
          </div>
        </Space>
      ) : null}
    </Drawer>
  );
}
