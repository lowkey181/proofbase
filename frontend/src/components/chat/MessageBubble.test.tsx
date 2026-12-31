import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { MessageBubble } from './MessageBubble';
import type { ChatMessage } from '@/features/chat/types';

function assistant(overrides: Partial<ChatMessage> = {}): ChatMessage {
  return {
    id: 'm1',
    role: 'assistant',
    content: '一线城市每晚不超过600元 [1]。',
    citations: [{ index: 1, chunkId: 'ck1', docId: 'd1', title: '差旅制度', pageNo: 1, sectionPath: '住宿标准', quote: '一线城市每晚不超过600元' }],
    traceId: 'trace-1',
    createdAt: new Date().toISOString(),
    ...overrides,
  };
}

describe('MessageBubble', () => {
  it('renders streaming content with clickable citation badges', () => {
    const onCitation = vi.fn();
    render(<MessageBubble message={assistant({ streaming: true })} onCitationClick={onCitation} />);
    expect(screen.getByTestId('message-content')).toHaveTextContent('一线城市每晚不超过600元');
    const badge = screen.getByRole('button', { name: '引用 1' });
    fireEvent.click(badge);
    expect(onCitation).toHaveBeenCalledWith(expect.objectContaining({ index: 1, chunkId: 'ck1' }));
  });

  it('keeps plain text when no citation matches a bracket marker', () => {
    render(<MessageBubble message={assistant({ citations: [] })} onCitationClick={() => undefined} />);
    expect(screen.getByTestId('message-content')).toHaveTextContent('[1]');
    expect(screen.queryByRole('button', { name: '引用 1' })).toBeNull();
  });

  it('shows the insufficient-evidence banner with degraded paths', () => {
    render(
      <MessageBubble
        message={assistant({ insufficientEvidence: true, content: '证据不足，无法根据当前知识库回答该问题。', citations: [], degraded: true, failedPaths: ['bm25'] })}
        onCitationClick={() => undefined}
      />,
    );
    expect(screen.getByText('证据不足')).toBeInTheDocument();
    expect(screen.getByText(/降级路径：bm25/)).toBeInTheDocument();
  });

  it('renders markdown headings, lists, bold text, tables and citations safely', () => {
    const md = [
      '## 对比结论',
      '',
      '- **缓存穿透**：查询不存在的数据 [1]',
      '- **缓存击穿**：热点 key 过期 [2]',
      '',
      '| 维度 | 击穿 | 穿透 |',
      '| --- | --- | --- |',
      '| 范围 | 单个 key | 不存在数据 |',
      '',
      '`code` 与 <script>alert(1)</script>',
    ].join('\n');
    render(
      <MessageBubble
        message={assistant({
          content: md,
          citations: [
            { index: 1, chunkId: 'c1', docId: 'd1', title: '文档', pageNo: 1, sectionPath: null, quote: 'q1' },
            { index: 2, chunkId: 'c2', docId: 'd1', title: '文档', pageNo: 1, sectionPath: null, quote: 'q2' },
          ],
        })}
        onCitationClick={() => undefined}
      />,
    );
    const root = screen.getByTestId('message-content');
    expect(screen.getByRole('heading', { name: '对比结论' })).toBeInTheDocument();
    expect(root.querySelectorAll('ul li')).toHaveLength(2);
    expect(root.querySelector('strong')).toHaveTextContent('缓存穿透');
    expect(root.querySelector('table')).not.toBeNull();
    expect(root.querySelectorAll('table th')).toHaveLength(3);
    expect(root.querySelector('code')).toHaveTextContent('code');
    expect(screen.getByRole('button', { name: '引用 1' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '引用 2' })).toBeInTheDocument();
    expect(root.textContent).not.toContain('**');
    expect(root.querySelector('script')).toBeNull();
  });

  it('distinguishes model-judged insufficient evidence from threshold fallback', () => {
    render(
      <MessageBubble
        message={assistant({
          insufficientEvidence: true,
          insufficientReason: 'MODEL',
          content: '证据不足，当前证据未涉及缓存击穿与缓存穿透的区别。',
          citations: [],
        })}
        onCitationClick={() => undefined}
      />,
    );
    expect(screen.getByText(/模型判定当前检索证据不足以回答问题/)).toBeInTheDocument();
  });

  it('shows an error block with code, traceId and regenerate while keeping generated content', () => {
    const onRegenerate = vi.fn();
    render(
      <MessageBubble
        message={assistant({ streaming: false, content: '已生成的一半内容', error: { code: 'STREAM_INTERRUPTED', message: '中断', traceId: 'trace-err' } })}
        onCitationClick={() => undefined}
        onRegenerate={onRegenerate}
      />,
    );
    expect(screen.getByTestId('message-content')).toHaveTextContent('已生成的一半内容');
    expect(screen.getByText(/生成失败（STREAM_INTERRUPTED）/)).toBeInTheDocument();
    expect(screen.getByText('trace-err')).toBeInTheDocument();
    fireEvent.click(screen.getAllByRole('button', { name: /重新生成/ })[0]);
    expect(onRegenerate).toHaveBeenCalledTimes(1);
  });

  it('shows usage footer and feedback actions when traceId is present', () => {
    const onFeedback = vi.fn();
    render(
      <MessageBubble
        message={assistant({ usage: { totalTokens: 484, latencyMs: 28, ttftMs: 12, cost: 0.004, promptTokens: 420, completionTokens: 64 } })}
        onCitationClick={() => undefined}
        onFeedback={onFeedback}
      />,
    );
    expect(screen.getByText(/tokens：484/)).toBeInTheDocument();
    expect(screen.getByText(/首字节：12 ms/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '无帮助' }));
    expect(onFeedback).toHaveBeenCalledWith('DOWN');
  });

  it('renders user messages as plain text', () => {
    render(
      <MessageBubble
        message={{ id: 'u1', role: 'user', content: '<img src=x onerror=alert(1)>', citations: [], createdAt: new Date().toISOString() }}
        onCitationClick={() => undefined}
      />,
    );
    expect(screen.getByTestId('message-user')).toHaveTextContent('<img src=x onerror=alert(1)>');
    expect(document.querySelector('img')).toBeNull();
  });
});
