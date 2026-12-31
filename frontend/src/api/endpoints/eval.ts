import { request } from '../client';
import type {
  ChunkSuggestion,
  EvalGenerateResult,
  EvalOutline,
  EvalQuestion,
  EvalQuestionPreview,
  EvalQuestionPreviewBatch,
  EvalReport,
  EvalRun,
  FailedSample,
  NewEvalQuestion,
  PageParams,
  PageResult,
} from '../types';

export const evalApi = {
  startRun: (payload: { kbId: string; snapshotId?: string; evalSetVersion?: string; baselineRunId?: string }) =>
    request<{ runId: string; status: string }>('/api/eval/runs', { method: 'POST', body: payload }),
  listRuns: (params: PageParams & { kbId?: string } = {}) =>
    request<PageResult<EvalRun>>('/api/eval/runs', {
      query: { kbId: params.kbId, page: params.page ?? 0, size: params.size ?? 20 },
    }),
  getRun: (runId: string) => request<EvalRun>(`/api/eval/runs/${encodeURIComponent(runId)}`),
  getReport: (runId: string) => request<EvalReport>(`/api/eval/runs/${encodeURIComponent(runId)}/report`),
  review: (
    runId: string,
    questionId: string,
    payload: { verdict?: 'CORRECT' | 'WRONG'; answerCorrect?: boolean; citationCorrect?: boolean; comment?: string },
  ) =>
    request<{ updated: number; questionId: string; verdict: string | null; answerCorrect?: boolean | null; citationCorrect?: boolean | null; comment?: string | null }>(
      `/api/eval/runs/${encodeURIComponent(runId)}/review`,
      { method: 'POST', body: { questionId, ...payload } },
    ),
  listQuestions: (params: PageParams & { version?: string; kbId?: string } = {}) =>
    request<PageResult<EvalQuestion>>('/api/eval/questions', {
      query: { kbId: params.kbId, version: params.version, page: params.page ?? 0, size: params.size ?? 20 },
    }),
  /**
   * POST /api/eval/questions accepts either a single question, an array, or { kbId, version, questions } and upserts by id.
   * When kbId is provided the questions belong to that knowledge space; otherwise they are treated as global.
   */
  addQuestions: (payload: { version?: string; kbId?: string; questions: NewEvalQuestion[] }) =>
    request<EvalQuestion[]>('/api/eval/questions', { method: 'POST', body: payload }),
  updateQuestion: (id: string, payload: NewEvalQuestion) =>
    request<EvalQuestion>(`/api/eval/questions/${encodeURIComponent(id)}`, { method: 'PUT', body: payload }),
  previewQuestion: (kbId: string, question: NewEvalQuestion & { id?: string }) =>
    request<EvalQuestionPreview>('/api/eval/questions/preview', { method: 'POST', body: { ...question, kbId } }),
  previewQuestions: (kbId: string, version: string, questions: NewEvalQuestion[]) =>
    request<EvalQuestionPreviewBatch>('/api/eval/questions/preview-batch', {
      method: 'POST',
      body: { kbId, version, questions },
    }),
  suggestChunks: (payload: {
    kbId: string;
    query?: string;
    docId?: string;
    keyword?: string;
    sectionPath?: string;
    topK?: number;
  }) => request<ChunkSuggestion[]>('/api/eval/questions/suggest-chunks', { method: 'POST', body: payload }),
  outline: (kbId: string) =>
    request<EvalOutline>('/api/eval/questions/outline', { query: { kbId } }),
  generateDrafts: (payload: {
    kbId: string;
    sections: Array<{ docId: string; sectionPath: string }>;
    countPerSection?: number;
    instructions?: string;
  }) => request<EvalGenerateResult>('/api/eval/questions/generate', { method: 'POST', body: payload }),
  deleteQuestion: (id: string) =>
    request<{ deleted: boolean; id: string }>(`/api/eval/questions/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  listFailedSamples: (params: PageParams & { kbId?: string } = {}) =>
    request<PageResult<FailedSample>>('/api/eval/failed-samples', {
      query: { kbId: params.kbId, page: params.page ?? 0, size: params.size ?? 20 },
    }),
  promoteFailedSamples: (ids?: string[]) =>
    request<EvalQuestion[]>('/api/eval/failed-samples/promote', {
      method: 'POST',
      body: ids && ids.length > 0 ? { ids } : undefined,
    }),
};
