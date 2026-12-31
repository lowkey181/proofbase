import { Alert, Button, Space, Tag, Tooltip, Typography } from 'antd';
import { CopyOutlined, DislikeOutlined, LikeOutlined, ReloadOutlined, StopOutlined } from '@ant-design/icons';
import type { Citation } from '@/api/types';
import { errorMessage } from '@/api/dictionaries';
import { CopyableText } from '@/components/common/CopyableText';
import type { ChatMessage } from '@/features/chat/types';
import { formatCost, formatDuration, formatNumber } from '@/utils/format';
import { renderMarkdown } from './MarkdownRenderer';

export interface MessageBubbleProps {
  message: ChatMessage;
  onCitationClick: (citation: Citation) => void;
  onRegenerate?: () => void;
  onFeedback?: (rating: 'UP' | 'DOWN') => void;
  onCopy?: (text: string) => void;
}

/**
 * Chat message bubble (F-CHAT-02 / 05 / 06 / 07): incremental plain-text content with citation badges, insufficient
 * evidence banner, error block that preserves generated content, usage footer and feedback actions.
 */
export function MessageBubble({ message, onCitationClick, onRegenerate, onFeedback, onCopy }: MessageBubbleProps) {
  if (message.role === 'user') {
    return (
      <div className="chat-bubble user" style={{ background: 'rgba(37,99,235,0.12)' }} data-testid="message-user">
        {message.content}
      </div>
    );
  }
  const citations = message.citations || [];
  const usage = message.usage;
  const hasUsage = usage && (usage.totalTokens !== undefined || usage.latencyMs !== undefined || usage.cost !== undefined);
  return (
    <div className="chat-bubble assistant" style={{ background: 'rgba(128,128,128,0.10)' }} data-testid="message-assistant">
      <Space size={6} wrap style={{ marginBottom: 4 }}>
        <Tag color="blue">助手</Tag>
        {message.intent ? <Tag>意图：{message.intent}</Tag> : null}
        {message.exactMatch ? <Tag color="gold">精确匹配</Tag> : null}
        {message.degraded ? <Tag color="orange">降级召回</Tag> : null}
        {message.streaming ? <Tag color="processing">生成中…</Tag> : null}
        {message.stopped ? <Tag>已停止</Tag> : null}
      </Space>

      {message.insufficientEvidence ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 8 }}
          message="证据不足"
          description={
            <span>
              {message.insufficientReason === 'THRESHOLD'
                ? '未检索到足够置信度的证据，以下为降级话术而非基于资料的结论。'
                : message.insufficientReason === 'MODEL'
                  ? '模型判定当前检索证据不足以回答问题，以下为说明。'
                  : '当前证据不足以支撑回答，以下为说明。'}
              {message.failedPaths && message.failedPaths.length > 0 ? ` 降级路径：${message.failedPaths.join('、')}。` : ''}
            </span>
          }
        />
      ) : null}

      {message.content ? (
        <div data-testid="message-content">{renderMarkdown(message.content, citations, onCitationClick)}</div>
      ) : message.streaming ? (
        <Typography.Text type="secondary">正在检索并生成…</Typography.Text>
      ) : null}

      {message.error ? (
        <Alert
          type="error"
          showIcon
          style={{ marginTop: 8 }}
          message={`生成失败（${message.error.code}）`}
          description={
            <Space direction="vertical" size={4}>
              <span>{errorMessage(message.error.code, message.error.message)}</span>
              {message.error.message && message.error.message !== errorMessage(message.error.code, message.error.message) ? (
                <Typography.Text type="secondary">后端说明：{message.error.message}</Typography.Text>
              ) : null}
              {message.error.traceId ? (
                <span>
                  traceId：<CopyableText text={message.error.traceId} label=" traceId" />
                </span>
              ) : null}
              {onRegenerate ? (
                <Button size="small" icon={<ReloadOutlined />} onClick={onRegenerate}>
                  重新生成
                </Button>
              ) : null}
            </Space>
          }
        />
      ) : null}

      {citations.length > 0 ? (
        <div style={{ marginTop: 8 }}>
          <Space size={4} wrap>
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              引用：
            </Typography.Text>
            {citations.map((c) => (
              <Button key={`${c.index}-${c.chunkId}`} size="small" type="link" style={{ paddingInline: 4 }} onClick={() => onCitationClick(c)}>
                [{c.index}] {c.title || c.docId}
                {c.pageNo !== null ? ` · 第${c.pageNo}页` : ''}
              </Button>
            ))}
          </Space>
        </div>
      ) : null}

      {hasUsage ? (
        <div style={{ marginTop: 8, fontSize: 12 }}>
          <Space size={12} wrap>
            {usage.totalTokens !== undefined ? <Typography.Text type="secondary">tokens：{formatNumber(usage.totalTokens)}</Typography.Text> : null}
            {usage.promptTokens !== undefined ? <Typography.Text type="secondary">prompt {usage.promptTokens} / completion {usage.completionTokens ?? 0}</Typography.Text> : null}
            {usage.latencyMs !== undefined ? <Typography.Text type="secondary">总耗时：{formatDuration(usage.latencyMs)}</Typography.Text> : null}
            {usage.ttftMs !== undefined && usage.ttftMs !== null ? <Typography.Text type="secondary">首字节：{formatDuration(usage.ttftMs)}</Typography.Text> : null}
            {usage.cost !== undefined ? <Typography.Text type="secondary">成本：{formatCost(usage.cost)}</Typography.Text> : null}
          </Space>
        </div>
      ) : null}

      {!message.streaming && message.traceId ? (
        <div style={{ marginTop: 8 }}>
          <Space size={8} wrap>
            <Typography.Text type="secondary" className="mono" style={{ fontSize: 11 }}>
              traceId: {message.traceId}
            </Typography.Text>
            <Tooltip title="复制 traceId">
              <Button size="small" type="text" icon={<CopyOutlined />} aria-label="复制 traceId" onClick={() => onCopy?.(message.traceId as string)} />
            </Tooltip>
            {onFeedback ? (
              <>
                <Button
                  size="small"
                  type={message.feedback === 'UP' ? 'primary' : 'text'}
                  icon={<LikeOutlined />}
                  aria-label="有帮助"
                  onClick={() => onFeedback('UP')}
                >
                  有帮助
                </Button>
                <Button
                  size="small"
                  type={message.feedback === 'DOWN' ? 'primary' : 'text'}
                  danger={message.feedback === 'DOWN'}
                  icon={<DislikeOutlined />}
                  aria-label="无帮助"
                  onClick={() => onFeedback('DOWN')}
                >
                  无帮助
                </Button>
              </>
            ) : null}
            {onRegenerate && !message.stopped ? (
              <Button size="small" type="text" icon={<ReloadOutlined />} onClick={onRegenerate}>
                重新生成
              </Button>
            ) : null}
            {message.stopped && onRegenerate ? (
              <Button size="small" type="text" icon={<ReloadOutlined />} onClick={onRegenerate}>
                重新生成
              </Button>
            ) : null}
            {message.stopped ? (
              <Tag icon={<StopOutlined />}>已中断</Tag>
            ) : null}
          </Space>
        </div>
      ) : null}
    </div>
  );
}
