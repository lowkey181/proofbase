import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { App, Button, Input, Modal, Progress, Space, Tag, Typography, Upload } from 'antd';
import { InboxOutlined, ReloadOutlined } from '@ant-design/icons';
import { useQueryClient } from '@tanstack/react-query';
import { ApiError } from '@/api/client';
import { errorMessage } from '@/api/dictionaries';
import { documentsApi } from '@/api/endpoints/documents';
import type { UploadResult } from '@/api/types';
import { formatBytes } from '@/utils/format';
import { newId } from '@/utils/id';

const SUPPORTED_EXT = ['.md', '.markdown', '.pdf', '.html', '.htm', '.txt', '.text', '.log', '.csv', '.xlsx', '.xls'];
const MAX_CONCURRENT = 3;

type TaskStatus = 'queued' | 'uploading' | 'success' | 'failed';

interface UploadTask {
  id: string;
  file: File;
  progress: number;
  status: TaskStatus;
  warning?: string;
  code?: string;
  message?: string;
  result?: UploadResult;
}

function extOf(name: string): string {
  const idx = name.lastIndexOf('.');
  return idx >= 0 ? name.slice(idx).toLowerCase() : '';
}

async function sniffMagic(file: File): Promise<string> {
  const head = new Uint8Array(await file.slice(0, 8).arrayBuffer());
  const startsWith = (sig: number[]) => sig.every((b, i) => head[i] === b);
  if (startsWith([0x50, 0x4b, 0x03, 0x04]) || startsWith([0x50, 0x4b, 0x05, 0x06])) return 'ZIP';
  if (startsWith([0x25, 0x50, 0x44, 0x46])) return 'PDF';
  if (startsWith([0xd0, 0xcf, 0x11, 0xe0])) return 'OLE2';
  if (startsWith([0x89, 0x50, 0x4e, 0x47])) return 'PNG';
  if (startsWith([0xff, 0xd8, 0xff])) return 'JPEG';
  return 'TEXT_OR_UNKNOWN';
}

/** Client-side pre-check (F-DOC-02): the backend remains the final judge, warnings never block the upload. */
async function precheck(file: File): Promise<{ error?: string; warning?: string }> {
  const ext = extOf(file.name);
  if (!SUPPORTED_EXT.includes(ext)) return { error: `不支持的文件类型：${ext || '无扩展名'}` };
  if (file.size === 0) return { error: '文件为空' };
  const magic = await sniffMagic(file);
  if (ext === '.pdf' && magic === 'ZIP') {
    return { warning: '文件魔数为 ZIP，疑似压缩包伪装成 PDF，将由后端裁决' };
  }
  if ((ext === '.xlsx' || ext === '.xls') && magic !== 'ZIP' && magic !== 'OLE2') {
    return { warning: '文件魔数与 Excel 不符，将由后端裁决' };
  }
  if (ext === '.pdf' && magic !== 'PDF') {
    return { warning: '文件魔数与 PDF 不符，将由后端裁决' };
  }
  return {};
}

export interface UploadModalProps {
  kbId: string;
  open: boolean;
  onClose: () => void;
}

/**
 * Multi-file upload panel (F-DOC-02 / F-DOC-03): concurrent uploads (max 3), per-file progress bar and result,
 * individual retry for failed items, client-side magic-number pre-check before the backend verdict.
 */
export function UploadModal({ kbId, open, onClose }: UploadModalProps) {
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [tasks, setTasks] = useState<UploadTask[]>([]);
  const [tagsInput, setTagsInput] = useState('');
  const controllers = useRef<Record<string, AbortController>>({});
  const tagsRef = useRef('');
  tagsRef.current = tagsInput;

  const patchTask = useCallback((id: string, patch: Partial<UploadTask>) => {
    setTasks((prev) => prev.map((t) => (t.id === id ? { ...t, ...patch } : t)));
  }, []);

  const startUpload = useCallback(
    async (task: UploadTask) => {
      const controller = new AbortController();
      controllers.current[task.id] = controller;
      patchTask(task.id, { status: 'uploading', progress: 0, code: undefined, message: undefined, result: undefined });
      const tags = tagsRef.current
        .split(',')
        .map((s) => s.trim())
        .filter(Boolean);
      try {
        const result = await documentsApi.upload(kbId, task.file, {
          tags,
          signal: controller.signal,
          onProgress: (percent) => patchTask(task.id, { progress: percent }),
        });
        patchTask(task.id, { status: 'success', progress: 100, result });
      } catch (err) {
        if (err instanceof ApiError) {
          const friendly = errorMessage(err.code, err.message);
          const detail = err.message && err.message !== friendly ? `（${err.message}）` : '';
          patchTask(task.id, { status: 'failed', code: err.code, message: `${friendly}${detail}` });
        } else if (err instanceof DOMException && err.name === 'AbortError') {
          patchTask(task.id, { status: 'failed', code: 'ABORTED', message: '已取消上传' });
        } else {
          patchTask(task.id, { status: 'failed', code: 'UNKNOWN', message: '上传失败' });
        }
      } finally {
        delete controllers.current[task.id];
        void queryClient.invalidateQueries({ queryKey: ['documents', kbId] });
        void queryClient.invalidateQueries({ queryKey: ['kb-doc-counts'] });
      }
    },
    [kbId, patchTask, queryClient],
  );

  const activeCount = useMemo(() => tasks.filter((t) => t.status === 'uploading').length, [tasks]);

  useEffect(() => {
    if (!open) return;
    if (activeCount >= MAX_CONCURRENT) return;
    const next = tasks.find((t) => t.status === 'queued');
    if (next) void startUpload(next);
  }, [tasks, activeCount, open, startUpload]);

  const addFiles = async (files: File[]) => {
    const checked = await Promise.all(
      files.map(async (file) => {
        const check = await precheck(file);
        const task: UploadTask = {
          id: newId(),
          file,
          progress: 0,
          status: check.error ? 'failed' : 'queued',
          warning: check.warning,
          code: check.error ? 'PRECHECK_FAILED' : undefined,
          message: check.error,
        };
        return task;
      }),
    );
    setTasks((prev) => [...prev, ...checked]);
    if (checked.some((t) => t.status === 'queued')) {
      void message.info(`已加入 ${checked.filter((t) => t.status === 'queued').length} 个文件，开始上传`);
    }
  };

  const retry = (task: UploadTask) => {
    patchTask(task.id, { status: 'queued', progress: 0, code: undefined, message: undefined });
  };

  const close = () => {
    Object.values(controllers.current).forEach((c) => c.abort());
    controllers.current = {};
    onClose();
  };

  const doneCount = tasks.filter((t) => t.status === 'success').length;
  const failedCount = tasks.filter((t) => t.status === 'failed').length;

  return (
    <Modal
      title="上传文档"
      open={open}
      onCancel={close}
      width={720}
      footer={
        <Space>
          <Button onClick={close}>关闭</Button>
        </Space>
      }
      destroyOnHidden={false}
    >
      <Space direction="vertical" style={{ width: '100%' }} size={10}>
        <Input
          placeholder="标签（逗号分隔，应用于本批全部文件，可选）"
          value={tagsInput}
          onChange={(e) => setTagsInput(e.target.value)}
          allowClear
        />
        <Upload.Dragger
          multiple
          showUploadList={false}
          beforeUpload={(file, fileList) => {
            if (file === fileList[0]) {
              void addFiles(fileList as File[]);
            }
            return false;
          }}
        >
          <p className="ant-upload-drag-icon">
            <InboxOutlined />
          </p>
          <p className="ant-upload-text">点击或拖拽文件到此处上传（可多选，最多 3 个并发）</p>
          <p className="ant-upload-hint">
            支持 Markdown / PDF / HTML / TXT / CSV / Excel；上传前会用文件魔数校验真实类型，伪装文件会提示并交由后端拒绝。
          </p>
        </Upload.Dragger>
        {tasks.length > 0 ? (
          <div>
            <Typography.Text type="secondary">
              共 {tasks.length} 个文件：成功 {doneCount}，失败 {failedCount}，进行中 {activeCount}
            </Typography.Text>
            <div style={{ marginTop: 8, maxHeight: 280, overflowY: 'auto' }}>
              {tasks.map((task) => (
                <div key={task.id} style={{ padding: '6px 0', borderBottom: '1px solid rgba(128,128,128,0.15)' }}>
                  <div style={{ display: 'flex', justifyContent: 'space-between', gap: 8, alignItems: 'center' }}>
                    <span className="nowrap-ellipsis" style={{ maxWidth: 420 }}>
                      {task.file.name}
                      <Typography.Text type="secondary" style={{ marginLeft: 6, fontSize: 12 }}>
                        {formatBytes(task.file.size)}
                      </Typography.Text>
                    </span>
                    <Space size={6}>
                      {task.status === 'success' ? (
                        <Tag color="green">成功 · {task.result?.parseStatus === 'PARSED' ? '已就绪' : task.result?.parseStatus}</Tag>
                      ) : null}
                      {task.status === 'failed' ? (
                        <>
                          <Tag color="red">{task.code === 'PRECHECK_FAILED' ? '预检未通过' : `失败 · ${task.code}`}</Tag>
                          {task.code !== 'PRECHECK_FAILED' ? (
                            <Button size="small" icon={<ReloadOutlined />} onClick={() => retry(task)}>
                              重试
                            </Button>
                          ) : null}
                        </>
                      ) : null}
                      {task.status === 'queued' ? <Tag>排队中</Tag> : null}
                    </Space>
                  </div>
                  {task.status === 'uploading' ? <Progress percent={task.progress} size="small" /> : null}
                  {task.warning ? (
                    <Typography.Text type="warning" style={{ fontSize: 12 }}>
                      {task.warning}
                    </Typography.Text>
                  ) : null}
                  {task.message ? (
                    <Typography.Text type="danger" style={{ fontSize: 12, display: 'block' }}>
                      {task.message}
                    </Typography.Text>
                  ) : null}
                  {task.result?.degradeActions?.length ? (
                    <Typography.Text type="secondary" style={{ fontSize: 12, display: 'block' }}>
                      降级动作：{task.result.degradeActions.join('、')}
                      {task.result.ocrMeta?.confusionRate !== undefined
                        ? ` · OCR 混淆率 ${task.result.ocrMeta.confusionRate.toFixed(4)}`
                        : ''}
                    </Typography.Text>
                  ) : null}
                </div>
              ))}
            </div>
          </div>
        ) : null}
      </Space>
    </Modal>
  );
}
