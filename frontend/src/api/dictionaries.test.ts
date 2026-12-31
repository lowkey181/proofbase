import { describe, expect, it } from 'vitest';
import { capabilitiesForRoles, capabilitiesFromBackend, errorDomain, errorMessage, ERROR_DICTIONARY, stageLabel } from './dictionaries';

describe('error dictionary', () => {
  it('maps the backend baseline error codes to Chinese copy and domains', () => {
    expect(errorMessage('INGEST_EMPTY_FILE')).toBe('文件为空');
    expect(errorMessage('BUILD_LOCKED')).toBe('该知识空间已有构建进行中');
    expect(errorMessage('EVAL_GATE_FAILED')).toBe('评测指标未达阈值，快照不可发布');
    expect(errorDomain('AUTH_FORBIDDEN')).toBe('AUTH');
    expect(errorDomain('INGEST_TYPE_MISMATCH')).toBe('INGEST');
    expect(errorDomain('RETRIEVAL_FILTER_INVALID')).toBe('RETRIEVAL');
  });

  it('shows detailed backend validation messages instead of the generic validation copy', () => {
    expect(errorMessage('VALIDATION_FAILED', '评测题期望片段未命中当前快照的可检索切片')).toBe('评测题期望片段未命中当前快照的可检索切片');
    expect(errorMessage('VALIDATION_FAILED')).toBe('请求参数不合法');
  });

  it('falls back to backend message or UNKNOWN for codes missing from the dictionary', () => {
    expect(errorMessage('SOME_NEW_CODE', '后端说明')).toBe('后端说明');
    expect(errorMessage('SOME_NEW_CODE')).toBe(ERROR_DICTIONARY.UNKNOWN.message);
    expect(errorDomain('SOME_NEW_CODE')).toBe('UNKNOWN');
  });

  it('covers every backend ErrorCode enum value', () => {
    const backendCodes = [
      'INGEST_EMPTY_FILE', 'INGEST_TOO_LARGE', 'INGEST_UNSUPPORTED_TYPE', 'INGEST_TYPE_MISMATCH', 'INGEST_PATH_TRAVERSAL',
      'INGEST_PARSE_FAILED', 'INGEST_PARSE_GATE_FAILED', 'CHUNK_VALIDATION_FAILED', 'BUILD_STATE_INVALID', 'BUILD_LOCKED',
      'BUILD_STAGE_FAILED', 'INDEX_MODEL_MISMATCH', 'INDEX_UNAVAILABLE', 'GRAPH_HOPS_EXCEEDED', 'GRAPH_ENTITY_NOT_FOUND',
      'RETRIEVAL_FILTER_INVALID', 'GENERATION_FORMAT_INVALID', 'EVAL_GATE_FAILED', 'EVAL_REPORT_INVALID',
      'AUTH_UNAUTHENTICATED', 'AUTH_FORBIDDEN', 'STORAGE_UNAVAILABLE', 'MODEL_UNAVAILABLE', 'RESOURCE_NOT_FOUND',
      'RESOURCE_CONFLICT', 'VALIDATION_FAILED', 'INTERNAL_ERROR',
    ];
    backendCodes.forEach((code) => expect(ERROR_DICTIONARY[code]).toBeDefined());
  });
});

describe('capabilities', () => {
  it('derives capability sets from roles', () => {
    expect(capabilitiesForRoles(['admin'])).toContain('ops:write');
    expect(capabilitiesForRoles(['editor'])).toContain('doc:write');
    expect(capabilitiesForRoles(['editor'])).not.toContain('ops:write');
    expect(capabilitiesForRoles(['viewer'])).toEqual(expect.arrayContaining(['kb:read', 'doc:read']));
    expect(capabilitiesForRoles(['viewer'])).not.toContain('doc:write');
    expect(capabilitiesForRoles(['viewer'])).not.toContain('ops:read');
    expect(capabilitiesForRoles(['viewer'])).not.toContain('audit:read');
    expect(capabilitiesForRoles([])).toEqual(['kb:read', 'eval:read', 'graph:read']);
  });

  it('maps backend capability names (document:write, graph:read, ...) onto the frontend capability set', () => {
    const editor = capabilitiesFromBackend(['kb:read', 'kb:write', 'document:write', 'build:write', 'deploy:write', 'eval:read', 'eval:write', 'ops:read'], ['editor']);
    expect(editor).toEqual(expect.arrayContaining(['kb:read', 'doc:read', 'doc:write', 'build:read', 'build:write', 'deploy:read', 'deploy:write', 'eval:read', 'eval:write', 'ops:read']));
    expect(editor).not.toContain('ops:write');
    const viewer = capabilitiesFromBackend(['kb:read', 'eval:read', 'graph:read', 'ops:read', 'audit:read'], ['viewer']);
    expect(viewer).toEqual(expect.arrayContaining(['kb:read', 'doc:read', 'build:read', 'deploy:read', 'eval:read', 'ops:read']));
    expect(viewer).not.toContain('doc:write');
    expect(capabilitiesFromBackend(undefined, ['admin'])).toContain('ops:write');
  });

  it('labels stages with Chinese names', () => {
    expect(stageLabel('bm25')).toBe('BM25 召回');
    expect(stageLabel('EVAL')).toBe('评测闸门');
    expect(stageLabel('unknown_stage')).toBe('unknown_stage');
  });
});
