import type { DocumentRecord, DocumentRevision } from '@/api/types';
import type { StatusColor } from '@/components/common/StatusTag';

export type DocStatusKey = 'READY' | 'PARSED' | 'PARSING' | 'PARSE_FAILED' | 'DELETED' | 'NONE';

export interface DerivedDocStatus {
  key: DocStatusKey;
  label: string;
  color: StatusColor;
  reason?: string | null;
}

/**
 * F-DOC-04 status derivation. The document list endpoint returns DocumentRecord only (no parse status), so the
 * status is derived from the latest revision fetched via GET /api/documents/{id}.
 */
export function deriveDocumentStatus(
  doc: Pick<DocumentRecord, 'deletedAt' | 'indexedAt' | 'activeRevisionId'>,
  latest?: DocumentRevision | null,
  active?: DocumentRevision | null,
): DerivedDocStatus {
  if (doc.deletedAt) return { key: 'DELETED', label: '已删除', color: 'default' };
  const rev = latest ?? active;
  if (!rev) return { key: 'NONE', label: '未解析', color: 'default' };
  if (rev.parseStatus === 'FAILED' || rev.status === 'FAILED') {
    return { key: 'PARSE_FAILED', label: '解析失败', color: 'error', reason: rev.parseError };
  }
  if (rev.parseStatus === 'PARSED' || rev.status === 'PARSED' || rev.status === 'CHUNKED' || rev.status === 'BUILT') {
    if (doc.indexedAt) return { key: 'READY', label: '已就绪', color: 'success' };
    return { key: 'PARSED', label: '已解析（待构建）', color: 'processing' };
  }
  return { key: 'PARSING', label: '解析中', color: 'processing' };
}
