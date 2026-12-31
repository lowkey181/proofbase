import { useEffect, useMemo, useRef, useState } from 'react';
import { Alert, App, Button, Card, Empty, Input, Modal, Pagination, Space, Tag, Tooltip, Typography } from 'antd';
import {
  DeleteOutlined,
  EditOutlined,
  FileSearchOutlined,
  PlusOutlined,
  SendOutlined,
  StopOutlined,
} from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams } from 'react-router-dom';
import type { Citation, ConversationDetail } from '@/api/types';
import { errorMessage } from '@/api/dictionaries';
import { chunksApi } from '@/api/endpoints/chunks';
import { documentsApi } from '@/api/endpoints/documents';
import { queryApi } from '@/api/endpoints/query';
import { searchApi } from '@/api/endpoints/search';
import { EvidenceDrawer } from '@/components/chat/EvidenceDrawer';
import { MessageBubble } from '@/components/chat/MessageBubble';
import { useChatStream } from '@/components/chat/useChatStream';
import { RawTextView } from '@/components/chunk/RawTextView';
import { ErrorState } from '@/components/common/ErrorState';
import { PageHeader } from '@/components/common/PageHeader';
import type { ChatMessage } from '@/features/chat/types';
import { useAppStore, type LocalConversation } from '@/stores/app';
import { copyText } from '@/utils/download';
import { formatCost, formatDateTime, formatNumber, truncateText } from '@/utils/format';
import { newId } from '@/utils/id';
import { queryKeys } from '@/utils/queryKeys';

const EMPTY_CONVERSATIONS: LocalConversation[] = [];

function detailToMessages(detail: ConversationDetail): ChatMessage[] {
  return detail.messages.map((m) => ({
    id: m.id,
    role: m.role === 'user' ? 'user' : 'assistant',
    content: m.content,
    citations: m.citations || [],
    createdAt: m.createdAt,
  }));
}

/** Chat page (F-CHAT-01..08): local conversation list, streaming answers, citations, evidence panel, raw jump. */
export default function ChatPage() {
  const { kbId = '' } = useParams();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { message: toast, modal } = App.useApp();
  const stream = useChatStream();

  const localConversations = useAppStore((s) => s.conversations[kbId] ?? EMPTY_CONVERSATIONS);
  const activeId = useAppStore((s) => s.activeConversation[kbId] ?? null);
  const addConversation = useAppStore((s) => s.addConversation);
  const updateConversation = useAppStore((s) => s.updateConversation);
  const renameConversation = useAppStore((s) => s.renameConversation);
  const removeConversation = useAppStore((s) => s.removeConversation);
  const replaceConversationId = useAppStore((s) => s.replaceConversationId);
  const setActiveConversation = useAppStore((s) => s.setActiveConversation);

  const [convPage, setConvPage] = useState(0);
  const convSize = 10;
  const { data: serverConversations } = useQuery({
    queryKey: queryKeys.conversations(kbId, { page: convPage, size: convSize }),
    queryFn: () => queryApi.conversations(kbId, { page: convPage, size: convSize }),
    enabled: Boolean(kbId),
    staleTime: 10_000,
  });

  // 合并服务端会话和只存在本地的待定/新会话（以及本地的 token/费用计数）。
  const conversations = useMemo<LocalConversation[]>(() => {
    const localById = new Map(localConversations.map((c) => [c.id, c]));
    const merged: LocalConversation[] = [];
    const serverIds = new Set<string>();
    for (const item of serverConversations?.items ?? []) {
      serverIds.add(item.id);
      const local = localById.get(item.id);
      merged.push({
        id: item.id,
        title: item.title || local?.title || truncateText('新会话', 24),
        createdAt: item.createdAt,
        updatedAt: item.updatedAt,
        totalTokens: local?.totalTokens ?? 0,
        totalCost: local?.totalCost ?? 0,
        turns: local?.turns || item.messageCount || 0,
        compressed: Boolean(item.summary?.compressedMessages),
        serverMessageCount: item.messageCount,
      });
    }
    for (const local of localConversations) {
      if (!serverIds.has(local.id)) merged.unshift(local);
    }
    return merged;
  }, [serverConversations, localConversations]);

  const messagesByConv = useAppStore((s) => s.conversationMessages);
  const setMessagesByConv = useAppStore((s) => s.setConversationMessages);
  const [input, setInput] = useState('');
  const [evidence, setEvidence] = useState<Citation | null>(null);
  const [rawTarget, setRawTarget] = useState<{ docId: string; chunkId: string; title?: string | null } | null>(null);
  const [renameTarget, setRenameTarget] = useState<LocalConversation | null>(null);
  const [renameValue, setRenameValue] = useState('');
  const [autoScroll, setAutoScroll] = useState(true);
  const listRef = useRef<HTMLDivElement>(null);

  const invalidateConversations = () => {
    void queryClient.invalidateQueries({ queryKey: ['conversations', kbId] });
  };

  const isLocalId = (id: string | null) => Boolean(id && id.startsWith('local-'));
  const detailQuery = useQuery({
    queryKey: queryKeys.conversation(activeId || 'none'),
    queryFn: () => queryApi.conversation(activeId as string),
    enabled: Boolean(activeId) && !isLocalId(activeId),
    staleTime: 0,
  });

  // 内存缓存（zustand，切路由不丢）里没有该会话的消息时，从服务端重新拉取，
  // 比如刷新页面后，或从列表打开历史会话时。
  // 流式输出进行中，或本地消息条数已不落后于服务端快照时，以本地为准，
  // 因为本地带着更完整的 trace/usage/feedback 字段；只有服务端严格更新（消息更多）才用服务端数据。
  useEffect(() => {
    if (!activeId || isLocalId(activeId)) return;
    const data = detailQuery.data;
    if (!data || data.id !== activeId) return;
    setMessagesByConv((prev) => {
      const existing = prev[activeId];
      if (existing && existing.some((m) => m.streaming)) return prev;
      if (existing && existing.length >= data.messages.length) return prev;
      return { ...prev, [activeId]: detailToMessages(data) };
    });
  }, [activeId, detailQuery.data, setMessagesByConv]);

  const messages = activeId ? messagesByConv[activeId] ?? [] : [];
  const lastAssistantId = [...messages].reverse().find((m) => m.role === 'assistant')?.id;
  const activeConversation = conversations.find((c) => c.id === activeId);

  const scrollToBottom = () => {
    const el = listRef.current;
    if (el) el.scrollTop = el.scrollHeight;
  };

  useEffect(() => {
    if (autoScroll) scrollToBottom();
  }, [messages, autoScroll]);

  const onScroll = () => {
    const el = listRef.current;
    if (!el) return;
    const nearBottom = el.scrollHeight - el.scrollTop - el.clientHeight < 48;
    setAutoScroll(nearBottom);
  };

  const patchAssistant = (convId: string, messageId: string, patch: Partial<ChatMessage> | ((m: ChatMessage) => ChatMessage)) => {
    setMessagesByConv((prev) => {
      const list = prev[convId] || [];
      return {
        ...prev,
        [convId]: list.map((m) => (m.id === messageId ? (typeof patch === 'function' ? patch(m) : { ...m, ...patch }) : m)),
      };
    });
  };

  const send = (rawQuery?: string) => {
    const text = (rawQuery ?? input).trim();
    if (!text || stream.streaming) return;
    setInput('');
    let convId = activeId;
    let temp = false;
    if (!convId) {
      convId = `local-${newId()}`;
      temp = true;
      const now = new Date().toISOString();
      addConversation(kbId, {
        id: convId,
        title: truncateText(text, 24),
        createdAt: now,
        updatedAt: now,
        totalTokens: 0,
        totalCost: 0,
        turns: 0,
      });
      setMessagesByConv((prev) => ({ ...prev, [convId as string]: [] }));
    }
    const now = new Date().toISOString();
    const userMsg: ChatMessage = { id: newId(), role: 'user', content: text, citations: [], createdAt: now };
    const assistantId = newId();
    const assistantMsg: ChatMessage = { id: assistantId, role: 'assistant', content: '', citations: [], streaming: true, createdAt: now };
    const initialConvId = convId;
    setMessagesByConv((prev) => ({ ...prev, [convId as string]: [...(prev[convId as string] || []), userMsg, assistantMsg] }));
    setAutoScroll(true);

    let currentConvId = convId;
    const update = (patch: Partial<ChatMessage> | ((m: ChatMessage) => ChatMessage)) => patchAssistant(currentConvId, assistantId, patch);

    void stream.start(
      { kbId, query: text, sessionId: temp ? undefined : convId },
      {
        onMeta: (e) => {
          if (e.sessionId && temp && currentConvId === initialConvId) {
            const realId = e.sessionId;
            replaceConversationId(kbId, initialConvId, realId);
            setMessagesByConv((prev) => {
              const next = { ...prev };
              next[realId] = next[initialConvId] || [];
              delete next[initialConvId];
              return next;
            });
            currentConvId = realId;
            invalidateConversations();
          }
          update({
            traceId: e.traceId,
            intent: e.intent,
            exactMatch: e.exactMatch,
            degraded: e.degraded,
            failedPaths: e.failedPaths,
          });
        },
        onDelta: (e) => update((m) => ({ ...m, content: m.content + e.text })),
        onReplace: (e) =>
          update((m) => ({
            ...m,
            content: e.text,
            citations: [],
            insufficientEvidence: false,
            insufficientReason: null,
          })),
        onCitation: (e) =>
          update((m) => ({
            ...m,
            citations: m.citations.some((c) => c.index === e.citation.index) ? m.citations : [...m.citations, e.citation],
          })),
        onDone: (e) => {
          update((m) => ({
            ...m,
            streaming: false,
            content: e.answer || m.content,
            insufficientEvidence: e.insufficientEvidence,
            insufficientReason: e.insufficientReason ?? null,
            traceId: e.traceId,
            usage: {
              ...m.usage,
              totalTokens: e.tokens,
              promptTokens: e.promptTokens ?? m.usage?.promptTokens,
              completionTokens: e.completionTokens ?? m.usage?.completionTokens,
              usageEstimated: e.usageEstimated,
              latencyMs: e.latencyMs,
              ttftMs: e.ttftMs ?? undefined,
              firstByteMs: e.firstByteMs ?? undefined,
            },
          }));
          const finalConvId = currentConvId;
          const appState = useAppStore.getState();
          const convMessages = appState.conversationMessages[finalConvId] || [];
          const assistant = convMessages.find((m) => m.id === assistantId);
          appState.recordChunkHits((assistant?.citations || []).map((c) => c.chunkId));
          const conv = useAppStore.getState().conversations[kbId]?.find((c) => c.id === finalConvId);
          if (conv) {
            updateConversation(kbId, finalConvId, {
              turns: (conv.turns || 0) + 1,
              totalTokens: (conv.totalTokens || 0) + e.tokens,
            });
          }
          invalidateConversations();
          void queryClient.invalidateQueries({ queryKey: queryKeys.conversation(finalConvId) });
          // 费用和阶段时间线随 trace 一起持久化；done 里的 prompt/completion 拆分保留，缺失时补上。
          setTimeout(() => {
            void searchApi
              .trace(e.traceId)
              .then((trace) => {
                patchAssistant(finalConvId, assistantId, (m) => ({
                  ...m,
                  stages: trace.stages?.stages ?? m.stages,
                  usage: {
                    ...m.usage,
                    promptTokens: trace.promptTokens ?? undefined,
                    completionTokens: trace.completionTokens ?? undefined,
                    cost: trace.cost ?? undefined,
                  },
                }));
                const latest = useAppStore.getState().conversations[kbId]?.find((c) => c.id === finalConvId);
                if (latest && typeof trace.cost === 'number') {
                  updateConversation(kbId, finalConvId, { totalCost: (latest.totalCost || 0) + trace.cost });
                }
              })
              .catch(() => undefined);
          }, 350);
        },
        onError: (e) => {
          update((m) => ({ ...m, streaming: false, error: { code: e.code, message: e.message, traceId: e.traceId } }));
        },
        onFinish: (reason) => {
          update((m) => ({ ...m, streaming: false, stopped: reason === 'aborted' ? true : m.stopped }));
        },
      },
    );
  };

  const regenerate = async (assistantMessageId: string) => {
    if (!activeId || stream.streaming) return;
    const convId = activeId;
    const list = messagesByConv[convId] || [];
    const idx = list.findIndex((m) => m.id === assistantMessageId);
    if (idx < 0) return;
    let userIdx = idx - 1;
    while (userIdx >= 0 && list[userIdx].role !== 'user') userIdx--;
    if (userIdx < 0) return;
    const userText = list[userIdx].content;
    if (!isLocalId(convId)) {
      try {
        await queryApi.deleteLastTurn(convId);
      } catch (err) {
        void toast.error(err instanceof Error ? errorMessage('UNKNOWN', err.message) : '删除上一轮会话失败，无法重新生成');
        return;
      }
    }
    // 删掉失败的/被中止的助手消息和对应的用户消息，然后重新发一次。
    setMessagesByConv((prev) => ({ ...prev, [convId]: (prev[convId] || []).filter((_, i) => i !== idx && i !== userIdx) }));
    if (!isLocalId(convId)) {
      invalidateConversations();
      void queryClient.invalidateQueries({ queryKey: queryKeys.conversation(convId) });
    }
    setTimeout(() => send(userText), 0);
  };

  const sendFeedback = async (assistantMessageId: string, rating: 'UP' | 'DOWN') => {
    if (!activeId) return;
    const target = (messagesByConv[activeId] || []).find((m) => m.id === assistantMessageId);
    if (!target?.traceId) {
      void toast.warning('该回答缺少 traceId，无法提交反馈');
      return;
    }
    try {
      await queryApi.feedback({ traceId: target.traceId, rating, comment: rating === 'DOWN' ? '用户负反馈' : undefined });
      patchAssistant(activeId, assistantMessageId, { feedback: rating });
      void toast.success(rating === 'UP' ? '感谢反馈' : '已记录负反馈，将自动进入失败样本集');
    } catch (err) {
      void toast.error(err instanceof Error ? errorMessage('UNKNOWN', err.message) : '反馈提交失败');
    }
  };

  const newConversation = () => {
    if (stream.streaming) {
      void toast.warning('当前回答生成中，请先停止再新建会话');
      return;
    }
    setActiveConversation(kbId, null);
    setEvidence(null);
  };

  const selectConversation = (id: string) => {
    if (stream.streaming) {
      void toast.warning('当前回答生成中，请先停止再切换会话');
      return;
    }
    setActiveConversation(kbId, id);
    setEvidence(null);
  };

  const renameMutation = useMutation({
    mutationFn: async (payload: { id: string; title: string }) => {
      if (isLocalId(payload.id)) return { id: payload.id, title: payload.title };
      return queryApi.renameConversation(payload.id, payload.title);
    },
    onSuccess: (res, payload) => {
      renameConversation(kbId, payload.id, payload.title);
      if (!isLocalId(payload.id)) {
        invalidateConversations();
        void queryClient.invalidateQueries({ queryKey: queryKeys.conversation(payload.id) });
      }
      void toast.success('会话已重命名');
      setRenameTarget(null);
      void res;
    },
    onError: (err: Error) => void toast.error(err.message || '重命名失败'),
  });

  const deleteMutation = useMutation({
    mutationFn: async (conv: LocalConversation) => {
      if (!isLocalId(conv.id)) await queryApi.deleteConversation(conv.id);
      return conv.id;
    },
    onSuccess: (id) => {
      if (activeId === id && stream.streaming) stream.stop();
      removeConversation(kbId, id);
      setMessagesByConv((prev) => {
        const next = { ...prev };
        delete next[id];
        return next;
      });
      queryClient.removeQueries({ queryKey: queryKeys.conversation(id) });
      invalidateConversations();
      void toast.success('会话已删除');
    },
    onError: (err: Error) => void toast.error(err.message || '删除会话失败'),
  });

  const deleteConversation = (conv: LocalConversation) => {
    modal.confirm({
      title: `确认删除会话「${conv.title}」？`,
      content: isLocalId(conv.id)
        ? '该会话尚未在服务端落库，删除后仅从本地列表移除。'
        : '将调用 DELETE /api/conversations/{id} 删除服务端会话及其全部消息记录，删除后不可恢复。',
      okText: '删除',
      okButtonProps: { danger: true },
      onOk: async () => {
        await deleteMutation.mutateAsync(conv);
      },
    });
  };

  const compressionInfo = useMemo(() => {
    const summary = detailQuery.data?.summary;
    if (summary && (summary.compressedMessages || summary.text)) {
      return {
        compressed: summary.compressedMessages ?? 0,
        text: summary.text ?? '',
        citations: summary.citations ?? [],
      };
    }
    return null;
  }, [detailQuery.data]);

  // 当前引用对应的原文上下文（F-CHAT-04）。
  const rawChunksQuery = useQuery({
    queryKey: queryKeys.chunks(rawTarget?.docId || 'none'),
    queryFn: () => documentsApi.chunks(rawTarget?.docId as string),
    enabled: Boolean(rawTarget?.docId),
  });

  const rawChunkFallbackQuery = useQuery({
    queryKey: queryKeys.chunkDetail(rawTarget?.chunkId || 'none'),
    queryFn: () => chunksApi.get(rawTarget!.chunkId),
    enabled: Boolean(rawTarget) && rawChunksQuery.data !== undefined &&
      !(rawChunksQuery.data ?? []).some((c) => c.id === rawTarget?.chunkId),
  });
  const rawContext = useMemo(() => {
    if (!rawTarget) return null;
    const ordered = [...(rawChunksQuery.data ?? [])].sort((a, b) => a.ordinal - b.ordinal);
    const idx = ordered.findIndex((c) => c.id === rawTarget.chunkId);
    if (idx >= 0) {
      const chunk = ordered[idx];
      const slice = ordered.slice(Math.max(0, idx - 2), Math.min(ordered.length, idx + 3));
      return { text: slice.map((c) => c.content).join('\n\n'), highlight: chunk.content, chunk, revisionId: chunk.revisionId };
    }
    const fallback = rawChunkFallbackQuery.data?.chunk;
    if (fallback) {
      return { text: fallback.content, highlight: fallback.content, chunk: fallback, revisionId: fallback.revisionId };
    }
    return null;
  }, [rawTarget, rawChunksQuery.data, rawChunkFallbackQuery.data]);
  const rawTextQuery = useQuery({
    queryKey: ['document-raw', rawTarget?.docId || 'none', rawContext?.revisionId ?? null, null] as const,
    queryFn: () => documentsApi.rawText(rawTarget!.docId, rawContext?.revisionId),
    enabled: Boolean(rawTarget?.docId) && Boolean(rawContext),
    staleTime: 60_000,
  });

  const cumulative = useMemo(() => {
    const totalTokens = messages.reduce((sum, m) => sum + (m.usage?.totalTokens || 0), 0);
    const totalCost = messages.reduce((sum, m) => sum + (m.usage?.cost || 0), 0);
    return { totalTokens, totalCost };
  }, [messages]);

  return (
    <div>
      <PageHeader
        title="问答会话"
        description="流式问答（POST /api/query/stream）：逐字追加、引用角标可点击查看证据并跳转原文；支持停止、重新生成与反馈。"
        breadcrumb={[{ title: '知识空间', to: '/kbs' }, { title: kbId, to: `/kbs/${kbId}/documents` }, { title: '问答会话' }]}
        extra={
          <Button type="primary" icon={<PlusOutlined />} onClick={newConversation} data-testid="new-conversation">
            新会话
          </Button>
        }
      />

      <div className="chat-layout">
        <Card size="small" title="会话列表（GET /api/conversations）" styles={{ body: { padding: 8 } }}>
          <Typography.Paragraph type="secondary" style={{ fontSize: 12, marginBottom: 8 }}>
            会话列表来自服务端（按当前用户与知识空间过滤）；重命名调用 PATCH /api/conversations/&#123;id&#125;，删除调用 DELETE /api/conversations/&#123;id&#125;。新会话首次发送后由流式 meta 事件返回的 sessionId 迁移为服务端会话。
          </Typography.Paragraph>
          {conversations.length === 0 ? (
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="还没有会话" />
          ) : (
            <Space direction="vertical" size={4} style={{ width: '100%' }}>
              {conversations.map((conv) => {
                const selected = conv.id === activeId;
                return (
                  <div
                    key={conv.id}
                    onClick={() => selectConversation(conv.id)}
                    style={{
                      padding: '6px 8px',
                      borderRadius: 6,
                      cursor: 'pointer',
                      background: selected ? 'rgba(37,99,235,0.12)' : 'transparent',
                    }}
                    data-testid={`conversation-${conv.id}`}
                  >
                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 4 }}>
                      <Tooltip title={conv.title}>
                        <Typography.Text strong ellipsis style={{ maxWidth: 130 }}>
                          {conv.title}
                        </Typography.Text>
                      </Tooltip>
                      <Space size={0}>
                        <Button
                          size="small"
                          type="text"
                          icon={<EditOutlined />}
                          aria-label="重命名会话"
                          onClick={(e) => {
                            e.stopPropagation();
                            setRenameTarget(conv);
                            setRenameValue(conv.title);
                          }}
                        />
                        <Button
                          size="small"
                          type="text"
                          danger
                          icon={<DeleteOutlined />}
                          aria-label="删除会话"
                          onClick={(e) => {
                            e.stopPropagation();
                            deleteConversation(conv);
                          }}
                        />
                      </Space>
                    </div>
                    <Typography.Text type="secondary" style={{ fontSize: 11 }}>
                      {conv.turns} 轮{conv.totalTokens > 0 ? ` · ${formatNumber(conv.totalTokens)} tokens` : ''} · {formatDateTime(conv.updatedAt)}
                    </Typography.Text>
                  </div>
                );
              })}
            </Space>
          )}
          {(serverConversations?.total ?? 0) > convSize ? (
            <div style={{ marginTop: 8, display: 'flex', justifyContent: 'center' }}>
              <Pagination
                size="small"
                simple
                current={convPage + 1}
                pageSize={convSize}
                total={serverConversations?.total ?? 0}
                onChange={(p) => setConvPage(p - 1)}
              />
            </div>
          ) : null}
        </Card>

        <Card
          size="small"
          title={
            <Space wrap>
              <span>{activeConversation?.title || detailQuery.data?.title || '新会话'}</span>
              {activeConversation ? (
                <Tag>
                  累计 {formatNumber(cumulative.totalTokens)} tokens · {formatCost(cumulative.totalCost)}
                </Tag>
              ) : null}
              {stream.streaming ? <Tag color="processing">流式生成中</Tag> : null}
            </Space>
          }
          extra={
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              事件：meta → delta → citation → done / error
            </Typography.Text>
          }
        >
          {compressionInfo ? (
            <Alert
              type="info"
              showIcon
              style={{ marginBottom: 8 }}
              message={`上下文已压缩：较早的 ${compressionInfo.compressed} 条消息已压缩为摘要，保留关键信息、引用映射与证据不足标记`}
              description={compressionInfo.text ? `摘要：${truncateText(compressionInfo.text, 160)}` : undefined}
            />
          ) : null}

          {detailQuery.error && messages.length === 0 ? (
            <ErrorState error={detailQuery.error} onRetry={() => void detailQuery.refetch()} compact />
          ) : null}

          <div className="chat-messages" ref={listRef} onScroll={onScroll} data-testid="chat-messages">
            {messages.length === 0 ? (
              <Empty
                image={Empty.PRESENTED_IMAGE_SIMPLE}
                description={
                  <span>
                    输入问题开始对话，例如「一线城市出差住宿费每晚限额是多少？」。
                    <br />
                    流式过程中可手动上滚查看历史，回到底部会恢复自动跟随。
                  </span>
                }
              />
            ) : (
              messages.map((m) => (
                <MessageBubble
                  key={m.id}
                  message={m}
                  onCitationClick={(c) => setEvidence(c)}
                  onRegenerate={m.id === lastAssistantId && !m.streaming ? () => void regenerate(m.id) : undefined}
                  onFeedback={m.role === 'assistant' && !m.streaming ? (rating) => void sendFeedback(m.id, rating) : undefined}
                  onCopy={(text) => {
                    void copyText(text).then((ok) => (ok ? toast.success('traceId 已复制') : toast.error('复制失败')));
                  }}
                />
              ))
            )}
          </div>

          <div style={{ marginTop: 8 }}>
            <Space.Compact style={{ width: '100%' }}>
              <Input.TextArea
                value={input}
                onChange={(e) => setInput(e.target.value)}
                autoSize={{ minRows: 1, maxRows: 4 }}
                placeholder="输入问题，Enter 发送，Shift+Enter 换行"
                disabled={stream.streaming}
                onPressEnter={(e) => {
                  if (!e.shiftKey) {
                    e.preventDefault();
                    send();
                  }
                }}
                data-testid="chat-input"
              />
              {stream.streaming ? (
                <Button danger icon={<StopOutlined />} onClick={() => stream.stop()} data-testid="chat-stop">
                  停止生成
                </Button>
              ) : (
                <Button type="primary" icon={<SendOutlined />} onClick={() => send()} disabled={!input.trim()} data-testid="chat-send">
                  发送
                </Button>
              )}
            </Space.Compact>
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              提示：done 事件只携带总 tokens、latencyMs 与 firstDeltaMs；prompt/completion 拆分、成本与阶段时间线在流结束后由 GET /api/traces/&#123;traceId&#125; 补齐。
            </Typography.Text>
          </div>
        </Card>
      </div>

      <EvidenceDrawer
        citation={evidence}
        onClose={() => setEvidence(null)}
        onLocate={(c) => {
          setRawTarget({ docId: c.docId, chunkId: c.chunkId, title: c.title });
          setEvidence(null);
        }}
      />

      <Modal
        title={renameTarget ? `重命名会话` : '重命名会话'}
        open={renameTarget !== null}
        onCancel={() => setRenameTarget(null)}
        onOk={async () => {
          if (!renameValue.trim()) {
            void toast.warning('请输入会话名称');
            return;
          }
          if (renameTarget) {
            await renameMutation.mutateAsync({ id: renameTarget.id, title: renameValue.trim() });
          }
        }}
        confirmLoading={renameMutation.isPending}
        okText="保存"
        destroyOnHidden
      >
        <Input value={renameValue} onChange={(e) => setRenameValue(e.target.value)} maxLength={60} showCount />
      </Modal>

      <Modal
        title="原文视图"
        open={rawTarget !== null}
        onCancel={() => setRawTarget(null)}
        width={820}
        footer={
          <Space>
            <Button onClick={() => setRawTarget(null)}>关闭</Button>
            {rawTarget ? (
              <Button
                type="primary"
                icon={<FileSearchOutlined />}
                onClick={() => navigate(`/kbs/${kbId}/documents/${rawTarget.docId}/chunks?chunk=${rawTarget.chunkId}`)}
              >
                在切片查看器中打开
              </Button>
            ) : null}
          </Space>
        }
        destroyOnHidden
      >
        {rawChunksQuery.isLoading || (rawContext === null && rawChunkFallbackQuery.isLoading) ? (
          <Typography.Text>加载原文切片…</Typography.Text>
        ) : rawChunksQuery.error && !rawContext ? (
          <ErrorState error={rawChunksQuery.error} onRetry={() => void rawChunksQuery.refetch()} compact />
        ) : rawContext ? (
          <>
            <Typography.Paragraph type="secondary">
              {rawTarget?.title || '文档'} · 切片 #{rawContext.chunk.ordinal} · 第 {rawContext.chunk.pageNo ?? '—'} 页 · 章节：
              {rawContext.chunk.sectionPath || '—'}（高亮为所选引用对应切片，优先使用原始文档解析文本，纯文本渲染）
            </Typography.Paragraph>
            {rawTextQuery.data ? (
              <RawTextView text={rawTextQuery.data.text || rawContext.text} highlight={rawContext.highlight} maxHeight={460} />
            ) : (
              <RawTextView text={rawContext.text} highlight={rawContext.highlight} maxHeight={460} />
            )}
          </>
        ) : (
          <Alert type="warning" showIcon message="未在当前活动版本切片中找到该引用对应的切片（可能已重建索引）" />
        )}
      </Modal>
    </div>
  );
}
