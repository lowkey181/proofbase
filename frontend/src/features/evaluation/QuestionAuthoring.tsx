import { useEffect, useMemo, useState } from 'react';
import {
  Alert,
  App,
  Button,
  Card,
  Checkbox,
  Col,
  Empty,
  Form,
  Input,
  Modal,
  Row,
  Select,
  Space,
  Table,
  Tag,
  Tooltip,
  Typography,
} from 'antd';
import { DeleteOutlined, RobotOutlined, SearchOutlined, ThunderboltOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError } from '@/api/client';
import { CATEGORY_LABELS, errorMessage } from '@/api/dictionaries';
import { documentsApi } from '@/api/endpoints/documents';
import { evalApi } from '@/api/endpoints/eval';
import { kbApi } from '@/api/endpoints/kb';
import { downloadText } from '@/utils/download';
import { queryKeys } from '@/utils/queryKeys';
import type {
  Chunk,
  ChunkSuggestion,
  EvalDraft,
  EvalOutlineDoc,
  EvalQuestion,
  EvalQuestionPreview,
  EvalQuestionPreviewBatchItem,
  NewEvalQuestion,
} from '@/api/types';

export interface PickedChunk {
  id: string;
  content: string;
  docTitle: string;
  ordinal: number;
  documentId?: string;
  sectionPath?: string | null;
  pageNo?: number | null;
}

interface FormValues {
  query: string;
  category: NewEvalQuestion['category'];
  expectedDocIds: string[];
  expectedSnippet?: string;
  note?: string;
}

function errorText(err: unknown): string {
  if (err instanceof ApiError) return errorMessage(err.code, err.message);
  return err instanceof Error ? err.message : '操作失败';
}

function useDebouncedValue<T>(value: T, delay = 500): T {
  const [debounced, setDebounced] = useState(value);
  useEffect(() => {
    const timer = window.setTimeout(() => setDebounced(value), delay);
    return () => window.clearTimeout(timer);
  }, [value, delay]);
  return debounced;
}

export function stripSectionPrefix(content: string): string {
  return (content ?? '').replace(/^【[^】]*】\s*/, '').trim();
}

export function deriveSnippet(content: string): string {
  const text = stripSectionPrefix(content);
  if (text.length <= 100) return text;
  const punctuation = ['。', '！', '？', '；', '\n'];
  let best = -1;
  for (const p of punctuation) {
    const idx = text.lastIndexOf(p, 99);
    if (idx > best) best = idx;
  }
  if (best >= 12) return text.slice(0, best + 1).trim();
  return text.slice(0, 100).trim();
}

function shortText(text: string, max = 180): string {
  return text.length > max ? `${text.slice(0, max)}…` : text;
}

function SuggestionCard({
  suggestion,
  picked,
  onAdd,
}: {
  suggestion: ChunkSuggestion;
  picked: boolean;
  onAdd: () => void;
}) {
  return (
    <div style={{ padding: 8, borderRadius: 6, background: 'rgba(128,128,128,0.06)', marginBottom: 6 }}>
      <Space wrap size={6} style={{ marginBottom: 4 }}>
        <Tag color="blue">{suggestion.docTitle}</Tag>
        {suggestion.sectionPath ? <Tag>{suggestion.sectionPath}</Tag> : null}
        {suggestion.pageNo !== null ? <Tag>第 {suggestion.pageNo} 页</Tag> : null}
        <span className="mono" style={{ fontSize: 11 }}>#{suggestion.ordinal}</span>
        {suggestion.source === 'retrieval' ? <Tag color="purple">相关度 {suggestion.score.toFixed(2)}</Tag> : <Tag>浏览</Tag>}
        <Button size="small" type="link" disabled={picked} onClick={onAdd}>
          {picked ? '已加入' : '加入期望切片'}
        </Button>
      </Space>
      <Typography.Paragraph style={{ marginBottom: 0, fontSize: 12 }} ellipsis={{ rows: 2, expandable: true, symbol: '展开' }}>
        {shortText(stripSectionPrefix(suggestion.content), 300)}
      </Typography.Paragraph>
    </div>
  );
}

function PreviewPanel({
  preview,
  loading,
  error,
  onAddDocs,
}: {
  preview: EvalQuestionPreview | undefined;
  loading: boolean;
  error: unknown;
  onAddDocs: (ids: string[]) => void;
}) {
  if (loading) {
    return <Typography.Text type="secondary">锚点校验中…</Typography.Text>;
  }
  if (error) {
    return <Alert type="warning" showIcon message="锚点校验请求失败" description={errorText(error)} />;
  }
  if (!preview) return null;
  const messages = [...preview.errors, ...preview.warnings];
  return (
    <Space direction="vertical" size={8} style={{ width: '100%' }}>
      <Alert
        type={preview.valid ? (preview.warnings.length > 0 ? 'warning' : 'success') : 'error'}
        showIcon
        message={
          preview.valid
            ? `锚点解析成功：命中 ${preview.resolvedCount} 个叶子切片${preview.snippetHitCount > 0 ? `，其中 ${preview.snippetHitCount} 个包含期望片段` : ''}`
            : '锚点校验未通过'
        }
        description={
          messages.length > 0 ? (
            <ul style={{ margin: 0, paddingLeft: 18 }}>
              {messages.map((m) => (
                <li key={m}>{m}</li>
              ))}
            </ul>
          ) : undefined
        }
      />
      {preview.otherDocs.length > 0 ? (
        <Space wrap>
          <Typography.Text type="secondary">其他包含该期望片段的文档：</Typography.Text>
          {preview.otherDocs.map((d) => (
            <Button key={d.documentId} size="small" onClick={() => onAddDocs([d.documentId])}>
              + {d.title}（{d.matchedChunkCount} 个切片）
            </Button>
          ))}
        </Space>
      ) : null}
      {preview.resolvedChunks.length > 0 ? (
        <div>
          <Typography.Text type="secondary">命中切片：</Typography.Text>
          <Space size={4} wrap>
            {preview.resolvedChunks.slice(0, 8).map((c) => (
              <Tooltip key={c.chunkId} title={shortText(c.content, 200)}>
                <Tag color={c.matchedSnippet ? 'green' : 'blue'}>
                  {c.docTitle} #{c.ordinal}
                </Tag>
              </Tooltip>
            ))}
            {preview.resolvedChunks.length > 8 ? <Tag>+{preview.resolvedChunks.length - 8}</Tag> : null}
          </Space>
        </div>
      ) : null}
    </Space>
  );
}

// ---------- 单题编辑器：推荐 + 章节浏览 ----------

export function QuestionEditorModal({
  open,
  kbId,
  version,
  editing,
  onClose,
  onSaved,
}: {
  open: boolean;
  kbId: string;
  version: string;
  editing?: EvalQuestion | null;
  onClose: () => void;
  onSaved: () => void;
}) {
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<FormValues>();
  const [pickedChunks, setPickedChunks] = useState<PickedChunk[]>([]);
  const [pickerDocId, setPickerDocId] = useState<string | undefined>();
  const [checkedChunkIds, setCheckedChunkIds] = useState<string[]>([]);
  const [docKeyword, setDocKeyword] = useState('');
  const [chunkKeyword, setChunkKeyword] = useState('');
  const [sectionFilter, setSectionFilter] = useState<string | undefined>();
  const [searchKeyword, setSearchKeyword] = useState('');
  const [submittedSearch, setSubmittedSearch] = useState('');

  const watchedQuery = Form.useWatch('query', form) ?? '';
  const watchedCategory = Form.useWatch('category', form) ?? 'SEMANTIC';
  const watchedDocsRaw = Form.useWatch('expectedDocIds', form);
  const watchedSnippet = Form.useWatch('expectedSnippet', form) ?? '';
  const watchedNote = Form.useWatch('note', form) ?? '';
  const watchedDocs = watchedDocsRaw ?? [];
  const debouncedQuery = useDebouncedValue(watchedQuery, 500);
  const debouncedSnippet = useDebouncedValue(watchedSnippet, 400);
  const pickedIds = useMemo(() => pickedChunks.map((c) => c.id), [pickedChunks]);

  useEffect(() => {
    if (!open) return;
    if (editing) {
      form.setFieldsValue({
        query: editing.query,
        category: (editing.category as NewEvalQuestion['category']) || 'SEMANTIC',
        expectedDocIds: editing.expectedDocIds || [],
        expectedSnippet: editing.expectedSnippet ?? undefined,
        note: editing.note ?? undefined,
      });
      setPickedChunks(
        (editing.expectedChunkIds || []).map((id) => ({
          id,
          content: '已保存的期望 chunk（未变更时将原样保留）',
          docTitle: '',
          ordinal: 0,
        })),
      );
    } else {
      form.setFieldsValue({ query: '', category: 'SEMANTIC', expectedDocIds: [], expectedSnippet: undefined, note: undefined });
      setPickedChunks([]);
    }
    setCheckedChunkIds([]);
    setPickerDocId(undefined);
    setDocKeyword('');
    setChunkKeyword('');
    setSectionFilter(undefined);
    setSearchKeyword('');
    setSubmittedSearch('');
  }, [open, editing, form]);

  const { data: docs } = useQuery({
    queryKey: queryKeys.documents(kbId, { scope: 'picker', q: docKeyword.trim() }, { page: 0, size: 100 }),
    queryFn: () => kbApi.documents(kbId, { page: 0, size: 100, q: docKeyword.trim() || undefined }),
    enabled: open && Boolean(kbId),
  });
  const { data: pickerChunks } = useQuery({
    queryKey: queryKeys.chunks(pickerDocId || 'none'),
    queryFn: () => documentsApi.chunks(pickerDocId as string),
    enabled: open && Boolean(pickerDocId),
  });
  const recommendationsQuery = useQuery({
    queryKey: ['eval-suggest', kbId, 'query', debouncedQuery] as const,
    queryFn: () => evalApi.suggestChunks({ kbId, query: debouncedQuery, topK: 8 }),
    enabled: open && Boolean(kbId) && debouncedQuery.trim().length >= 4,
    staleTime: 30_000,
  });
  const searchQuery = useQuery({
    queryKey: ['eval-suggest', kbId, 'search', submittedSearch] as const,
    queryFn: () => evalApi.suggestChunks({ kbId, keyword: submittedSearch, topK: 20 }),
    enabled: open && Boolean(kbId) && submittedSearch.trim().length >= 2,
    staleTime: 30_000,
  });
  const previewQuery = useQuery({
    queryKey: ['eval-preview', kbId, editing?.id ?? 'new', watchedQuery, watchedCategory, watchedDocs, debouncedSnippet, watchedNote, pickedIds] as const,
    queryFn: () =>
      evalApi.previewQuestion(kbId, {
        id: editing?.id,
        query: watchedQuery.trim(),
        category: watchedCategory as NewEvalQuestion['category'],
        expectedDocIds: watchedDocs,
        expectedSnippet: debouncedSnippet.trim() || undefined,
        expectedChunkIds: pickedIds,
        note: watchedNote.trim() || undefined,
      }),
    enabled: open && Boolean(kbId) && watchedDocs.length > 0 && watchedQuery.trim().length > 0,
    staleTime: 0,
  });

  const pickerLeafChunks = useMemo(() => {
    const all = pickerChunks ?? [];
    const parentIds = new Set(all.map((c) => c.parentChunkId).filter((v): v is string => Boolean(v)));
    return all.filter((c) => !parentIds.has(c.id));
  }, [pickerChunks]);
  const pickerSections = useMemo(() => {
    const map = new Map<string, Chunk[]>();
    for (const c of pickerLeafChunks) {
      const key = (c.sectionPath || '').trim();
      const list = map.get(key) ?? [];
      list.push(c);
      map.set(key, list);
    }
    return Array.from(map.entries()).map(([sectionPath, chunks]) => ({
      sectionPath,
      chunks: [...chunks].sort((a, b) => a.ordinal - b.ordinal),
    }));
  }, [pickerLeafChunks]);
  const visibleSections = useMemo(() => {
    const kw = chunkKeyword.trim().toLowerCase();
    return pickerSections
      .filter((s) => !sectionFilter || s.sectionPath === sectionFilter)
      .map((s) => ({
        ...s,
        chunks: s.chunks.filter(
          (c) =>
            !kw ||
            c.content.toLowerCase().includes(kw) ||
            (c.sectionPath || '').toLowerCase().includes(kw),
        ),
      }))
      .filter((s) => s.chunks.length > 0);
  }, [pickerSections, sectionFilter, chunkKeyword]);

  const addDocs = (ids: string[]) => {
    const current = (form.getFieldValue('expectedDocIds') as string[] | undefined) ?? [];
    const merged = Array.from(new Set([...current, ...ids]));
    if (merged.length !== current.length) form.setFieldValue('expectedDocIds', merged);
  };

  const addChunk = (c: {
    chunkId: string;
    documentId: string;
    docTitle: string;
    ordinal: number;
    content: string;
    sectionPath?: string | null;
    pageNo?: number | null;
  }) => {
    setPickedChunks((prev) =>
      prev.some((p) => p.id === c.chunkId)
        ? prev
        : [
            ...prev,
            {
              id: c.chunkId,
              content: c.content,
              docTitle: c.docTitle,
              ordinal: c.ordinal,
              documentId: c.documentId,
              sectionPath: c.sectionPath ?? null,
              pageNo: c.pageNo ?? null,
            },
          ],
    );
    if (c.documentId) addDocs([c.documentId]);
    const snippet = form.getFieldValue('expectedSnippet') as string | undefined;
    if ((!snippet || !snippet.trim()) && c.content) {
      form.setFieldValue('expectedSnippet', deriveSnippet(c.content));
    }
  };

  const addCheckedChunks = () => {
    const selected = (pickerChunks ?? []).filter((c) => checkedChunkIds.includes(c.id));
    const docTitle = (docs?.items ?? []).find((d) => d.id === pickerDocId)?.title || '';
    for (const c of selected) {
      addChunk({
        chunkId: c.id,
        documentId: c.documentId || pickerDocId || '',
        docTitle,
        ordinal: c.ordinal,
        content: c.content,
        sectionPath: c.sectionPath,
        pageNo: c.pageNo,
      });
    }
    if (pickerDocId) addDocs([pickerDocId]);
    setCheckedChunkIds([]);
  };

  const saveMutation = useMutation({
    mutationFn: async (values: FormValues) => {
      const question: NewEvalQuestion = {
        query: values.query.trim(),
        category: values.category,
        expectedDocIds: values.expectedDocIds || [],
        expectedSnippet: values.expectedSnippet?.trim() || undefined,
        expectedChunkIds: pickedChunks.map((c) => c.id),
        note: values.note?.trim() || undefined,
        version: editing?.version || version,
        kbId,
      };
      if (editing) return [await evalApi.updateQuestion(editing.id, question)];
      return evalApi.addQuestions({ version, kbId, questions: [question] });
    },
    onSuccess: () => {
      void message.success(editing ? '评测题已更新' : '题目已保存');
      form.resetFields();
      setPickedChunks([]);
      setCheckedChunkIds([]);
      setPickerDocId(undefined);
      void queryClient.invalidateQueries({ queryKey: ['eval-questions'] });
      onSaved();
    },
    onError: (err: unknown) => void message.error(errorText(err)),
  });

  return (
    <Modal
      title={editing ? `编辑评测题 · ${editing.id}` : '新增评测题'}
      open={open}
      onCancel={onClose}
      onOk={() => form.submit()}
      confirmLoading={saveMutation.isPending}
      okText="保存题目"
      okButtonProps={{ disabled: previewQuery.data?.valid === false }}
      width={1040}
      destroyOnHidden
    >
      <Form form={form} layout="vertical" initialValues={{ category: 'SEMANTIC', expectedDocIds: [] }} onFinish={(values) => saveMutation.mutate(values)}>
        <Form.Item label="问题（query）" name="query" rules={[{ required: true, message: '请输入问题' }]}>
          <Input.TextArea rows={2} placeholder="例如：一线城市出差住宿费每晚限额是多少？" data-testid="question-query" />
        </Form.Item>
        <Row gutter={12}>
          <Col span={8}>
            <Form.Item label="类别（category）" name="category" rules={[{ required: true }]}>
              <Select options={Object.entries(CATEGORY_LABELS).map(([value, label]) => ({ value, label: `${label}（${value}）` }))} />
            </Form.Item>
          </Col>
          <Col span={16}>
            <Form.Item label="期望命中的文档（expected_doc_ids）" name="expectedDocIds" rules={[{ required: true, message: '请选择至少一个期望文档' }]}>
              <Select
                mode="multiple"
                showSearch
                optionFilterProp="label"
                placeholder="选择期望命中的文档（可多选；从推荐/搜索加入切片时会自动带入）"
                options={(docs?.items ?? []).map((d) => ({ value: d.id, label: `${d.title}（${d.sourceName || d.id}）` }))}
              />
            </Form.Item>
          </Col>
        </Row>
        <Form.Item label="期望片段（expected_snippet，稳定锚点）" name="expectedSnippet" extra="取自原文的连续片段；填写后优先按片段解析，留空则使用下方勾选的期望切片（V-09）">
          <Input placeholder="选择切片后会自动填入建议片段，可自行修改" />
        </Form.Item>
        <Form.Item label="备注（note）" name="note">
          <Input placeholder="可选" />
        </Form.Item>
      </Form>

      <Card size="small" title="智能推荐切片（根据当前问题自动召回）" style={{ marginBottom: 10 }}>
        {watchedQuery.trim().length < 4 ? (
          <Typography.Text type="secondary">输入至少 4 个字的问题后自动推荐相关切片。</Typography.Text>
        ) : recommendationsQuery.isLoading ? (
          <Typography.Text type="secondary">正在检索推荐切片…</Typography.Text>
        ) : recommendationsQuery.error ? (
          <Alert type="warning" showIcon message="推荐切片失败" description={errorText(recommendationsQuery.error)} />
        ) : (recommendationsQuery.data ?? []).length === 0 ? (
          <Typography.Text type="secondary">没有召回相关切片，可尝试下方跨文档搜索或按文档浏览。</Typography.Text>
        ) : (
          <div style={{ maxHeight: 230, overflow: 'auto' }}>
            {(recommendationsQuery.data ?? []).map((s) => (
              <SuggestionCard
                key={s.chunkId}
                suggestion={s}
                picked={pickedIds.includes(s.chunkId)}
                onAdd={() => addChunk(s)}
              />
            ))}
          </div>
        )}
      </Card>

      <Card size="small" title="跨文档搜索切片" style={{ marginBottom: 10 }}>
        <Input.Search
          allowClear
          value={searchKeyword}
          onChange={(e) => {
            setSearchKeyword(e.target.value);
            if (!e.target.value) setSubmittedSearch('');
          }}
          onSearch={(v) => setSubmittedSearch(v.trim())}
          placeholder="输入关键词或自然语言问题，跨全部文档搜索切片"
          enterButton={<SearchOutlined />}
          loading={searchQuery.isFetching}
          aria-label="跨文档搜索切片"
        />
        {submittedSearch.trim().length >= 2 ? (
          <div style={{ marginTop: 8, maxHeight: 210, overflow: 'auto' }}>
            {searchQuery.isLoading ? (
              <Typography.Text type="secondary">搜索中…</Typography.Text>
            ) : searchQuery.error ? (
              <Alert type="warning" showIcon message="切片搜索失败" description={errorText(searchQuery.error)} />
            ) : (searchQuery.data ?? []).length === 0 ? (
              <Typography.Text type="secondary">未找到匹配切片。</Typography.Text>
            ) : (
              (searchQuery.data ?? []).map((s) => (
                <SuggestionCard
                  key={s.chunkId}
                  suggestion={s}
                  picked={pickedIds.includes(s.chunkId)}
                  onAdd={() => addChunk(s)}
                />
              ))
            )}
          </div>
        ) : null}
      </Card>

      <Card size="small" title="按文档浏览并选择切片" style={{ marginBottom: 10 }}>
        <Space wrap style={{ marginBottom: 8 }}>
          <Input.Search
            allowClear
            style={{ width: 200 }}
            placeholder="搜索文档（服务端）"
            onSearch={(v) => setDocKeyword(v)}
            onChange={(e) => { if (!e.target.value) setDocKeyword(''); }}
            aria-label="搜索文档"
          />
          <Select
            style={{ width: 300 }}
            allowClear
            placeholder="选择文档以加载其活动版本切片"
            value={pickerDocId}
            options={(docs?.items ?? []).map((d) => ({ value: d.id, label: d.title }))}
            onChange={(v) => {
              setPickerDocId(v);
              setCheckedChunkIds([]);
              setSectionFilter(undefined);
              setChunkKeyword('');
            }}
            aria-label="选择文档"
          />
          <Input
            allowClear
            style={{ width: 180 }}
            placeholder="过滤切片内容/章节"
            value={chunkKeyword}
            onChange={(e) => setChunkKeyword(e.target.value)}
            aria-label="过滤切片"
          />
          <Select
            allowClear
            style={{ width: 240 }}
            placeholder="按章节筛选"
            value={sectionFilter}
            options={pickerSections.map((s) => ({
              value: s.sectionPath,
              label: `${s.sectionPath || '（无章节）'}（${s.chunks.length}）`,
            }))}
            onChange={setSectionFilter}
            aria-label="按章节筛选"
          />
          <Button size="small" disabled={checkedChunkIds.length === 0} onClick={addCheckedChunks}>
            添加所选切片（{checkedChunkIds.length}）
          </Button>
        </Space>
        {pickerDocId ? (
          <div style={{ maxHeight: 260, overflow: 'auto', border: '1px solid rgba(128,128,128,0.2)', borderRadius: 6, padding: 8 }}>
            {visibleSections.length === 0 ? (
              <Typography.Text type="secondary">该文档暂无可选切片</Typography.Text>
            ) : (
              <Checkbox.Group value={checkedChunkIds} onChange={(vals) => setCheckedChunkIds(vals.map(String))} style={{ width: '100%' }}>
                <Space direction="vertical" size={10} style={{ width: '100%' }}>
                  {visibleSections.map((section) => {
                    const ids = section.chunks.map((c) => c.id);
                    const allChecked = ids.every((id) => checkedChunkIds.includes(id));
                    return (
                      <div key={section.sectionPath || '__none__'}>
                        <Space wrap size={4} style={{ marginBottom: 4 }}>
                          <Typography.Text strong>{section.sectionPath || '（无章节）'}</Typography.Text>
                          <Tag>{section.chunks.length} 个叶子切片</Tag>
                          <Button
                            size="small"
                            type="link"
                            onClick={() =>
                              setCheckedChunkIds((prev) =>
                                allChecked ? prev.filter((id) => !ids.includes(id)) : Array.from(new Set([...prev, ...ids])),
                              )
                            }
                          >
                            {allChecked ? '取消本节' : '全选本节'}
                          </Button>
                        </Space>
                        <Space direction="vertical" size={2} style={{ width: '100%', paddingLeft: 8 }}>
                          {section.chunks.map((c) => (
                            <Checkbox key={c.id} value={c.id} style={{ alignItems: 'flex-start' }}>
                              <span className="mono">#{c.ordinal}</span> {shortText(stripSectionPrefix(c.content), 90)}
                            </Checkbox>
                          ))}
                        </Space>
                      </div>
                    );
                  })}
                </Space>
              </Checkbox.Group>
            )}
          </div>
        ) : null}
        {pickedChunks.length > 0 ? (
          <div style={{ marginTop: 8 }}>
            <Typography.Text type="secondary">已选期望 chunk（{pickedChunks.length}），原文片段供核对：</Typography.Text>
            <Space direction="vertical" size={4} style={{ width: '100%', marginTop: 4 }}>
              {pickedChunks.map((c) => (
                <div key={c.id} style={{ padding: 6, borderRadius: 6, background: 'rgba(128,128,128,0.08)' }}>
                  <Space wrap>
                    <Tag color="blue">#{c.ordinal}</Tag>
                    <Typography.Text type="secondary">{c.docTitle || c.documentId || '已保存切片'}</Typography.Text>
                    {c.sectionPath ? <Typography.Text type="secondary">{c.sectionPath}</Typography.Text> : null}
                    <Button size="small" type="link" danger onClick={() => setPickedChunks((prev) => prev.filter((x) => x.id !== c.id))}>
                      移除
                    </Button>
                  </Space>
                  <div style={{ fontSize: 12 }}>{shortText(stripSectionPrefix(c.content), 160)}</div>
                </div>
              ))}
            </Space>
          </div>
        ) : null}
      </Card>

      {watchedDocs.length > 0 && watchedQuery.trim().length > 0 ? (
        <Card size="small" title="锚点校验预览">
          <PreviewPanel
            preview={previewQuery.data}
            loading={previewQuery.isLoading}
            error={previewQuery.error}
            onAddDocs={addDocs}
          />
        </Card>
      ) : null}
    </Modal>
  );
}

// ---------- 按文档章节批量生成 ----------

interface DraftRow extends EvalDraft {
  key: string;
  selected: boolean;
  expectedSnippet: string;
}

const SECTION_SEP = '\u0001';
const sectionKey = (docId: string, sectionPath: string) => `${docId}${SECTION_SEP}${sectionPath}`;

export function BulkGenerateModal({
  open,
  kbId,
  version,
  onClose,
  onSaved,
}: {
  open: boolean;
  kbId: string;
  version: string;
  onClose: () => void;
  onSaved: () => void;
}) {
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [selectedKeys, setSelectedKeys] = useState<string[]>([]);
  const [countPerSection, setCountPerSection] = useState(2);
  const [instructions, setInstructions] = useState('');
  const [drafts, setDrafts] = useState<DraftRow[]>([]);
  const [fallback, setFallback] = useState(false);
  const [modelName, setModelName] = useState<string | null>(null);

  useEffect(() => {
    if (!open) return;
    setSelectedKeys([]);
    setCountPerSection(2);
    setInstructions('');
    setDrafts([]);
    setFallback(false);
    setModelName(null);
  }, [open]);

  const outlineQuery = useQuery({
    queryKey: queryKeys.evalOutline(kbId),
    queryFn: () => evalApi.outline(kbId),
    enabled: open && Boolean(kbId),
  });
  const docs = outlineQuery.data?.docs ?? [];
  const docOptions = docs.map((d) => ({ value: d.docId, label: d.title }));

  const toggleSection = (docId: string, sectionPath: string, checked: boolean) => {
    const key = sectionKey(docId, sectionPath);
    setSelectedKeys((prev) => (checked ? Array.from(new Set([...prev, key])) : prev.filter((k) => k !== key)));
  };
  const toggleDoc = (doc: EvalOutlineDoc, checked: boolean) => {
    const keys = doc.sections.map((s) => sectionKey(doc.docId, s.sectionPath));
    setSelectedKeys((prev) => (checked ? Array.from(new Set([...prev, ...keys])) : prev.filter((k) => !keys.includes(k))));
  };

  const generateMutation = useMutation({
    mutationFn: () => {
      const sections = selectedKeys.map((key) => {
        const idx = key.indexOf(SECTION_SEP);
        return { docId: key.slice(0, idx), sectionPath: key.slice(idx + 1) };
      });
      return evalApi.generateDrafts({
        kbId,
        sections,
        countPerSection,
        instructions: instructions.trim() || undefined,
      });
    },
    onSuccess: (res) => {
      setDrafts(
        (res.items ?? []).map((d, i) => ({
          ...d,
          key: `draft-${Date.now()}-${i}`,
          selected: d.valid !== false,
          expectedSnippet: d.expectedSnippet ?? '',
        })),
      );
      setFallback(Boolean(res.fallback));
      setModelName(res.model ?? null);
      if ((res.items ?? []).length === 0) void message.warning('模型未生成可用草稿，请调整选择或说明后重试');
    },
    onError: (err: unknown) => void message.error(errorText(err)),
  });

  const updateDraft = (key: string, patch: Partial<DraftRow>) => {
    setDrafts((prev) => prev.map((d) => (d.key === key ? { ...d, ...patch } : d)));
  };

  const saveMutation = useMutation({
    mutationFn: async () => {
      const chosen = drafts.filter((d) => d.selected);
      if (chosen.length === 0) throw new Error('请至少勾选一道草稿');
      for (const d of chosen) {
        if (!d.query.trim()) throw new Error('草稿问题不能为空');
      }
      const questions: NewEvalQuestion[] = chosen.map((d) => ({
        query: d.query.trim(),
        category: d.category as NewEvalQuestion['category'],
        expectedDocIds: d.expectedDocIds,
        expectedSnippet: d.expectedSnippet.trim() || undefined,
        expectedChunkIds: d.expectedChunkIds,
        note: d.note ?? undefined,
        version,
        kbId,
      }));
      const preview = await evalApi.previewQuestions(kbId, version, questions);
      if (preview.items.some((item) => !item.valid)) {
        const byKey = new Map<string, EvalQuestionPreviewBatchItem>();
        chosen.forEach((d, i) => {
          const item = preview.items[i];
          if (item) byKey.set(d.key, item);
        });
        setDrafts((prev) =>
          prev.map((d) => {
            const item = byKey.get(d.key);
            return item
              ? { ...d, valid: item.valid, errors: item.errors, warnings: item.warnings, otherDocs: item.otherDocs, resolvedCount: item.resolvedCount }
              : d;
          }),
        );
        throw new Error('部分草稿锚点校验未通过，请修正标红题目后再保存');
      }
      return evalApi.addQuestions({ version, kbId, questions });
    },
    onSuccess: (created) => {
      void message.success(`已保存 ${created.length} 道评测题`);
      void queryClient.invalidateQueries({ queryKey: ['eval-questions'] });
      onSaved();
      onClose();
    },
    onError: (err: unknown) => void message.error(errorText(err)),
  });

  return (
    <Modal
      title="批量生成评测题草稿"
      open={open}
      onCancel={onClose}
      width={1180}
      destroyOnHidden
      footer={
        <Space>
          <Button onClick={onClose}>关闭</Button>
          <Button
            icon={<RobotOutlined />}
            loading={generateMutation.isPending}
            disabled={selectedKeys.length === 0}
            onClick={() => generateMutation.mutate()}
          >
            生成草稿
          </Button>
          <Button
            type="primary"
            loading={saveMutation.isPending}
            disabled={drafts.filter((d) => d.selected).length === 0}
            onClick={() => saveMutation.mutate()}
          >
            保存所选题目（{drafts.filter((d) => d.selected).length}）
          </Button>
        </Space>
      }
    >
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 10 }}
        message="从文档章节批量出题"
        description="选择文档章节后，模型会根据章节原文生成可编辑草稿；期望片段必须是原文连续片段。所有草稿需要人工确认后才会保存。"
      />
      {outlineQuery.isLoading ? (
        <Typography.Text type="secondary">加载文档与章节大纲…</Typography.Text>
      ) : outlineQuery.error ? (
        <Alert type="error" showIcon message="加载大纲失败" description={errorText(outlineQuery.error)} />
      ) : docs.length === 0 ? (
        <Empty description="当前知识空间没有可用切片，请先完成构建" />
      ) : (
        <>
          <Card size="small" title="选择文档 / 章节" style={{ marginBottom: 10 }}>
            <div style={{ maxHeight: 260, overflow: 'auto' }}>
              {docs.map((doc) => {
                const keys = doc.sections.map((s) => sectionKey(doc.docId, s.sectionPath));
                const checkedCount = keys.filter((k) => selectedKeys.includes(k)).length;
                return (
                  <Card
                    key={doc.docId}
                    size="small"
                    style={{ marginBottom: 8 }}
                    title={
                      <Checkbox
                        checked={keys.length > 0 && checkedCount === keys.length}
                        indeterminate={checkedCount > 0 && checkedCount < keys.length}
                        onChange={(e) => toggleDoc(doc, e.target.checked)}
                      >
                        {doc.title}
                      </Checkbox>
                    }
                    extra={<Tag>{doc.chunkCount} 个叶子切片 / {doc.sections.length} 个章节</Tag>}
                  >
                    <Space direction="vertical" size={2} style={{ width: '100%' }}>
                      {doc.sections.map((sec) => {
                        const key = sectionKey(doc.docId, sec.sectionPath);
                        return (
                          <Checkbox
                            key={key}
                            checked={selectedKeys.includes(key)}
                            onChange={(e) => toggleSection(doc.docId, sec.sectionPath, e.target.checked)}
                          >
                            <Space size={4} wrap>
                              <span>{sec.sectionPath || '（无章节）'}</span>
                              <Tag>{sec.chunkCount} 切片</Tag>
                              <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                                {shortText(sec.sampleContent, 70)}
                              </Typography.Text>
                            </Space>
                          </Checkbox>
                        );
                      })}
                    </Space>
                  </Card>
                );
              })}
            </div>
            <Space wrap style={{ marginTop: 8 }}>
              <span>每章节生成题数：</span>
              <Select
                style={{ width: 90 }}
                value={countPerSection}
                onChange={setCountPerSection}
                options={[1, 2, 3, 4, 5].map((n) => ({ value: n, label: `${n} 题` }))}
              />
              <Input
                style={{ width: 380 }}
                value={instructions}
                onChange={(e) => setInstructions(e.target.value)}
                placeholder="可选：出题偏好，如“侧重原理对比、覆盖高频考点”"
                maxLength={200}
              />
              <Typography.Text type="secondary">已选 {selectedKeys.length} 个章节</Typography.Text>
            </Space>
          </Card>

          {fallback ? (
            <Alert
              type="warning"
              showIcon
              style={{ marginBottom: 10 }}
              message="模型未返回有效 JSON，已生成规则草稿"
              description="请重点核对问题与期望片段，或检查生成模型配置后重新生成。"
            />
          ) : null}

          {drafts.length > 0 ? (
            <Card
              size="small"
              title={`生成草稿（${drafts.length} 题${modelName ? ` · ${modelName}` : ''}）`}
              style={{ marginBottom: 10 }}
            >
              <Table<DraftRow>
                size="small"
                rowKey="key"
                dataSource={drafts}
                pagination={false}
                scroll={{ x: 1180, y: 320 }}
                rowSelection={{
                  selectedRowKeys: drafts.filter((d) => d.selected).map((d) => d.key),
                  onChange: (keys) => {
                    const set = new Set(keys.map(String));
                    setDrafts((prev) => prev.map((d) => ({ ...d, selected: set.has(d.key) })));
                  },
                }}
                columns={[
                  {
                    title: '问题',
                    dataIndex: 'query',
                    width: 250,
                    render: (v: string, r) => (
                      <Input.TextArea
                        size="small"
                        autoSize={{ minRows: 1, maxRows: 3 }}
                        value={v}
                        onChange={(e) => updateDraft(r.key, { query: e.target.value })}
                      />
                    ),
                  },
                  {
                    title: '类别',
                    dataIndex: 'category',
                    width: 110,
                    render: (v: string, r) => (
                      <Select
                        size="small"
                        style={{ width: 100 }}
                        value={v}
                        options={Object.entries(CATEGORY_LABELS).map(([value, label]) => ({ value, label }))}
                        onChange={(value) => updateDraft(r.key, { category: value })}
                      />
                    ),
                  },
                  {
                    title: '来源',
                    key: 'source',
                    width: 200,
                    render: (_: unknown, r) => (
                      <div>
                        <Tag color="blue">{r.docTitle}</Tag>
                        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                          {r.sectionPath || '（无章节）'}
                        </Typography.Text>
                      </div>
                    ),
                  },
                  {
                    title: '期望文档',
                    dataIndex: 'expectedDocIds',
                    width: 190,
                    render: (v: string[], r) => (
                      <Select
                        size="small"
                        mode="multiple"
                        style={{ width: 180 }}
                        value={v}
                        options={docOptions}
                        onChange={(value) => updateDraft(r.key, { expectedDocIds: value })}
                      />
                    ),
                  },
                  {
                    title: '期望片段',
                    dataIndex: 'expectedSnippet',
                    width: 240,
                    render: (v: string, r) => (
                      <Input.TextArea
                        size="small"
                        autoSize={{ minRows: 1, maxRows: 3 }}
                        value={v}
                        onChange={(e) => updateDraft(r.key, { expectedSnippet: e.target.value })}
                      />
                    ),
                  },
                  {
                    title: '校验',
                    key: 'valid',
                    width: 150,
                    render: (_: unknown, r) => {
                      const notes = [...r.errors, ...r.warnings];
                      return (
                        <Space direction="vertical" size={2}>
                          <Tag color={r.valid ? (r.warnings.length > 0 ? 'orange' : 'green') : 'red'}>
                            {r.valid ? (r.warnings.length > 0 ? '有效（有提醒）' : '有效') : '需修正'}
                          </Tag>
                          {notes.length > 0 ? (
                            <Tooltip title={<div>{notes.map((n) => <div key={n}>{n}</div>)}</div>}>
                              <Typography.Text type="secondary" style={{ fontSize: 12, cursor: 'help' }}>
                                {notes[0]}
                              </Typography.Text>
                            </Tooltip>
                          ) : null}
                        </Space>
                      );
                    },
                  },
                  {
                    title: '',
                    key: 'actions',
                    width: 50,
                    render: (_: unknown, r) => (
                      <Button
                        size="small"
                        type="text"
                        danger
                        icon={<DeleteOutlined />}
                        onClick={() => setDrafts((prev) => prev.filter((d) => d.key !== r.key))}
                      />
                    ),
                  },
                ]}
              />
            </Card>
          ) : (
            <Typography.Text type="secondary">
              尚未生成草稿。选择章节后点击“生成草稿”，生成结果会显示在这里供编辑和确认。
            </Typography.Text>
          )}
        </>
      )}
    </Modal>
  );
}

// ---------- JSONL 导入向导，逐行校验 ----------

interface ImportRow {
  line: number;
  query: string;
  question: NewEvalQuestion | null;
  parseError: string | null;
  preview?: EvalQuestionPreviewBatchItem | null;
}

const TEMPLATE_JSONL = [
  '{"query":"一线城市出差住宿费每晚限额是多少？","category":"SEMANTIC","expected_doc_ids":["policy.md"],"expected_snippet":"一线城市每晚不超过600元"}',
  '{"query":"年假需要提前几天申请？","category":"KEYWORD","expected_doc_ids":["policy.md"],"expected_snippet":"提前3个工作日"}',
].join('\n');

function parseImportLines(text: string, version: string, kbId: string): ImportRow[] {
  const lines = text.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
  const rows: ImportRow[] = [];
  for (let i = 0; i < lines.length; i++) {
    const lineNo = i + 1;
    let raw: Record<string, unknown>;
    try {
      raw = JSON.parse(lines[i]) as Record<string, unknown>;
    } catch {
      rows.push({ line: lineNo, query: '', question: null, parseError: `第 ${lineNo} 行不是合法 JSON` });
      continue;
    }
    const query = String(raw.query ?? '').trim();
    if (!query) {
      rows.push({ line: lineNo, query: '', question: null, parseError: `第 ${lineNo} 行缺少 query` });
      continue;
    }
    const expectedDocIds = Array.isArray(raw.expected_doc_ids)
      ? raw.expected_doc_ids.map(String)
      : Array.isArray(raw.expectedDocIds)
        ? raw.expectedDocIds.map(String)
        : [];
    const expectedChunkIds = Array.isArray(raw.expected_chunk_ids)
      ? raw.expected_chunk_ids.map(String)
      : Array.isArray(raw.expectedChunkIds)
        ? raw.expectedChunkIds.map(String)
        : [];
    rows.push({
      line: lineNo,
      query,
      parseError: null,
      question: {
        query,
        category: String(raw.category ?? 'SEMANTIC').toUpperCase() as NewEvalQuestion['category'],
        expectedDocIds,
        expectedChunkIds,
        expectedSnippet: (raw.expected_snippet ?? raw.expectedSnippet ?? undefined) as string | undefined,
        note: (raw.note ?? undefined) as string | undefined,
        version,
        kbId,
      },
    });
  }
  return rows;
}

export function ImportQuestionsModal({
  open,
  kbId,
  version,
  onClose,
  onImported,
}: {
  open: boolean;
  kbId: string;
  version: string;
  onClose: () => void;
  onImported: () => void;
}) {
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [text, setText] = useState('');
  const [rows, setRows] = useState<ImportRow[]>([]);
  const [summary, setSummary] = useState<{ valid: number; errors: number; warnings: number } | null>(null);
  const [selectedLines, setSelectedLines] = useState<number[]>([]);

  useEffect(() => {
    if (!open) return;
    setText('');
    setRows([]);
    setSummary(null);
    setSelectedLines([]);
  }, [open]);

  const previewMutation = useMutation({
    mutationFn: async () => {
      const parsed = parseImportLines(text, version, kbId);
      if (parsed.length === 0) throw new Error('没有可导入的题目');
      const validQuestions = parsed.filter((r) => r.question).map((r) => r.question as NewEvalQuestion);
      if (validQuestions.length === 0) {
        setRows(parsed);
        setSummary(null);
        setSelectedLines([]);
        throw new Error('所有行都无法解析，请修正 JSON 后重试');
      }
      const result = await evalApi.previewQuestions(kbId, version, validQuestions);
      let idx = 0;
      const enriched: ImportRow[] = parsed.map((r) => {
        if (!r.question) return r;
        const item = result.items[idx] ?? null;
        idx += 1;
        return { ...r, preview: item };
      });
      setRows(enriched);
      setSummary({ valid: result.validCount, errors: result.errorCount, warnings: result.warningCount });
      setSelectedLines(
        enriched
          .filter((r) => r.question && r.preview?.valid)
          .map((r) => r.line),
      );
    },
    onError: (err: unknown) => void message.error(errorText(err)),
  });

  const importMutation = useMutation({
    mutationFn: async () => {
      const selected = rows.filter((r) => selectedLines.includes(r.line) && r.question && r.preview?.valid);
      if (selected.length === 0) throw new Error('请至少选择一道校验通过的题目');
      return evalApi.addQuestions({ version, kbId, questions: selected.map((r) => r.question as NewEvalQuestion) });
    },
    onSuccess: (created) => {
      void message.success(`已导入 ${created.length} 道评测题`);
      void queryClient.invalidateQueries({ queryKey: ['eval-questions'] });
      onImported();
      onClose();
    },
    onError: (err: unknown) => void message.error(errorText(err)),
  });

  return (
    <Modal
      title="批量导入评测题（JSONL 校验向导）"
      open={open}
      onCancel={onClose}
      width={1080}
      destroyOnHidden
      footer={
        <Space>
          <Button onClick={onClose}>关闭</Button>
          <Button loading={previewMutation.isPending} onClick={() => previewMutation.mutate()}>
            解析并校验
          </Button>
          <Button
            type="primary"
            loading={importMutation.isPending}
            disabled={selectedLines.length === 0}
            onClick={() => importMutation.mutate()}
          >
            导入所选（{selectedLines.length}）
          </Button>
        </Space>
      }
    >
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 8 }}
        message="每行一个 JSON 对象"
        description="字段：query、category（KEYWORD/SEMANTIC/RELATIONAL）、expected_doc_ids、expected_snippet、note。先解析并校验，错误行可修改后重新校验；仅校验通过的题目可导入。"
      />
      <Space style={{ marginBottom: 8 }}>
        <Button
          size="small"
          icon={<ThunderboltOutlined />}
          onClick={() => downloadText('eval-questions-template.jsonl', TEMPLATE_JSONL, 'application/jsonl;charset=utf-8')}
        >
          下载模板
        </Button>
        <Typography.Text type="secondary">
          校验会解析期望文档与片段、提示其他包含该片段的文档以及重复问题。
        </Typography.Text>
      </Space>
      <Input.TextArea
        rows={8}
        value={text}
        onChange={(e) => {
          setText(e.target.value);
          setRows([]);
          setSummary(null);
          setSelectedLines([]);
        }}
        placeholder={TEMPLATE_JSONL}
        aria-label="JSONL 导入内容"
      />
      {summary ? (
        <Alert
          style={{ marginTop: 8 }}
          type={summary.errors > 0 ? 'warning' : summary.warnings > 0 ? 'warning' : 'success'}
          showIcon
          message={`共校验 ${rows.length} 行：通过 ${summary.valid} 题，有提醒 ${summary.warnings} 题，错误 ${summary.errors} 题`}
        />
      ) : null}
      {rows.length > 0 ? (
        <Table<ImportRow>
          style={{ marginTop: 8 }}
          size="small"
          rowKey="line"
          dataSource={rows}
          pagination={false}
          scroll={{ x: 980, y: 300 }}
          rowSelection={{
            selectedRowKeys: selectedLines,
            onChange: (keys) => setSelectedLines(keys.map(Number)),
            getCheckboxProps: (r) => ({ disabled: !(r.question && r.preview?.valid) }),
          }}
          columns={[
            { title: '行', dataIndex: 'line', width: 50 },
            { title: '问题', dataIndex: 'query', width: 220, render: (v: string, r) => v || r.question?.query || '—' },
            { title: '类别', width: 100, render: (_: unknown, r) => r.question?.category || '—' },
            {
              title: '期望文档',
              width: 160,
              render: (_: unknown, r) => (r.question?.expectedDocIds?.length ? r.question.expectedDocIds.map((d) => <Tag key={d}>{d.slice(0, 10)}</Tag>) : '—'),
            },
            {
              title: '期望片段',
              width: 190,
              render: (_: unknown, r) => (r.question?.expectedSnippet ? shortText(r.question.expectedSnippet, 60) : '—'),
            },
            {
              title: '校验结果',
              width: 260,
              render: (_: unknown, r) => {
                if (r.parseError) return <Tag color="red">{r.parseError}</Tag>;
                if (!r.preview) return <Tag>未校验</Tag>;
                const notes = [...r.preview.errors, ...r.preview.warnings];
                return (
                  <Space direction="vertical" size={2}>
                    <Tag color={r.preview.valid ? (r.preview.warnings.length > 0 ? 'orange' : 'green') : 'red'}>
                      {r.preview.valid
                        ? `通过 · 命中 ${r.preview.resolvedCount} 个切片${r.preview.warnings.length > 0 ? '（有提醒）' : ''}`
                        : '校验失败'}
                    </Tag>
                    {notes.length > 0 ? (
                      <Tooltip title={<div>{notes.map((n) => <div key={n}>{n}</div>)}</div>}>
                        <Typography.Text type="secondary" style={{ fontSize: 12, cursor: 'help' }}>
                          {notes[0]}
                        </Typography.Text>
                      </Tooltip>
                    ) : null}
                    {r.preview.otherDocs.length > 0 ? (
                      <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                        其他文档也包含该片段：{r.preview.otherDocs.map((d) => d.title).join('、')}
                      </Typography.Text>
                    ) : null}
                  </Space>
                );
              },
            },
          ]}
        />
      ) : null}
    </Modal>
  );
}
