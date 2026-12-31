package com.example.kb.service;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.common.PageQuery;
import com.example.kb.common.PageResult;
import com.example.kb.domain.AclEntry;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.DocumentRevision;
import com.example.kb.domain.Kb;
import com.example.kb.ingest.ParseService;
import com.example.kb.ingest.storage.ObjectStorage;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.OutboxRepository;
import com.example.kb.security.AclService;
import com.example.kb.security.AuditService;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 文档管理（D-02、D-12、D-13、D-14）。 */
@Service
public class DocumentService {

    private final CatalogRepository catalog;
    private final ContentRepository content;
    private final AclService aclService;
    private final AuditService audit;
    private final OutboxRepository outbox;
    private final ObjectStorage storage;
    private final com.example.kb.retrieval.QueryCache cache;
    private final ParseService parseService;

    public DocumentService(CatalogRepository catalog, ContentRepository content, AclService aclService,
                           AuditService audit, OutboxRepository outbox, ObjectStorage storage,
                           com.example.kb.retrieval.QueryCache cache, ParseService parseService) {
        this.catalog = catalog;
        this.content = content;
        this.aclService = aclService;
        this.audit = audit;
        this.outbox = outbox;
        this.storage = storage;
        this.cache = cache;
        this.parseService = parseService;
    }

    public record DocumentDetail(DocumentRecord document, DocumentRevision activeRevision,
                                 DocumentRevision latestRevision) {
    }

    public PageResult<DocumentRecord> listByKb(String kbId, Actor actor, PageQuery page) {
        return listByKb(kbId, actor, page, null, null, null, null, null);
    }

    public PageResult<DocumentRecord> listByKb(String kbId, Actor actor, PageQuery page, String q, String tag,
                                               String status, String sort, String order) {
        Kb kb = aclService.requireReadKb(kbId, actor);
        List<DocumentRecord> visible = new ArrayList<>();
        String keyword = q == null ? "" : q.trim().toLowerCase();
        String statusKey = status == null ? "" : status.trim().toUpperCase();
        String tagFilter = tag == null ? "" : tag.trim();
        for (DocumentRecord doc : catalog.listDocumentsByKb(kbId, false)) {
            if (!aclService.canRead(kb, doc, actor)) {
                continue;
            }
            if (!keyword.isEmpty()) {
                String title = doc.title() == null ? "" : doc.title().toLowerCase();
                String source = doc.sourceName() == null ? "" : doc.sourceName().toLowerCase();
                if (!title.contains(keyword) && !source.contains(keyword) && !doc.id().toLowerCase().contains(keyword)) {
                    continue;
                }
            }
            if (!tagFilter.isEmpty() && (doc.tags() == null || doc.tags().stream().noneMatch(t -> t.equals(tagFilter)))) {
                continue;
            }
            if (!statusKey.isEmpty() && !"ALL".equals(statusKey)) {
                DocumentRevision latest = catalog.latestRevision(doc.id()).orElse(null);
                DocumentRevision active = doc.activeRevisionId() == null ? null
                        : catalog.findRevision(doc.activeRevisionId()).orElse(null);
                if (!statusKey.equals(deriveStatusKey(doc, latest, active))) {
                    continue;
                }
            }
            visible.add(doc);
        }
        String sortField = sort == null || sort.isBlank() ? "updatedAt" : sort.trim();
        boolean asc = "asc".equalsIgnoreCase(order);
        visible.sort((a, b) -> {
            int cmp;
            switch (sortField) {
                case "title" -> cmp = String.valueOf(a.title()).compareToIgnoreCase(String.valueOf(b.title()));
                case "createdAt" -> cmp = a.createdAt().compareTo(b.createdAt());
                default -> cmp = a.updatedAt().compareTo(b.updatedAt());
            }
            return asc ? cmp : -cmp;
        });
        int from = Math.min(visible.size(), page.offset());
        int to = Math.min(visible.size(), from + page.size());
        return PageResult.of(visible.subList(from, to), page, visible.size());
    }

    /** 列表页用的文档信息增强：服务端过滤/排序，外加 revision 状态、页数和分块数。 */
    public PageResult<Map<String, Object>> listSummaries(String kbId, Actor actor, PageQuery page, String q, String tag,
                                                         String status, String sort, String order) {
        Kb kb = aclService.requireReadKb(kbId, actor);
        String keyword = q == null ? "" : q.trim().toLowerCase();
        String statusKey = status == null ? "" : status.trim().toUpperCase();
        String tagFilter = tag == null ? "" : tag.trim();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (DocumentRecord doc : catalog.listDocumentsByKb(kbId, false)) {
            if (!aclService.canRead(kb, doc, actor)) {
                continue;
            }
            if (!keyword.isEmpty()) {
                String title = doc.title() == null ? "" : doc.title().toLowerCase();
                String source = doc.sourceName() == null ? "" : doc.sourceName().toLowerCase();
                if (!title.contains(keyword) && !source.contains(keyword) && !doc.id().toLowerCase().contains(keyword)) {
                    continue;
                }
            }
            if (!tagFilter.isEmpty() && (doc.tags() == null || doc.tags().stream().noneMatch(t -> t.equals(tagFilter)))) {
                continue;
            }
            DocumentRevision latest = catalog.latestRevision(doc.id()).orElse(null);
            DocumentRevision active = doc.activeRevisionId() == null ? null
                    : catalog.findRevision(doc.activeRevisionId()).orElse(null);
            String derived = deriveStatusKey(doc, latest, active);
            if (!statusKey.isEmpty() && !"ALL".equals(statusKey) && !statusKey.equals(derived)) {
                continue;
            }
            DocumentRevision rev = latest != null ? latest : active;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", doc.id());
            m.put("kbId", doc.kbId());
            m.put("title", doc.title());
            m.put("sourceUri", doc.sourceUri());
            m.put("sourceName", doc.sourceName());
            m.put("fileType", doc.fileType());
            m.put("tags", doc.tags());
            m.put("acl", doc.acl());
            m.put("activeRevisionId", doc.activeRevisionId());
            m.put("deletedAt", doc.deletedAt());
            m.put("createdBy", doc.createdBy());
            m.put("createdAt", doc.createdAt());
            m.put("updatedAt", doc.updatedAt());
            m.put("indexedAt", doc.indexedAt());
            m.put("indexRevisionId", doc.indexRevisionId());
            m.put("indexSnapshotId", doc.indexSnapshotId());
            m.put("metadata", doc.metadata());
            m.put("parseStatus", derived);
            m.put("parseError", rev == null ? null : rev.parseError());
            m.put("pageCount", rev == null ? null : rev.pageCount());
            m.put("chunkCount", rev == null ? 0L : content.countChunksByRevision(rev.id()));
            m.put("revisionVersion", rev == null ? null : rev.version());
            rows.add(m);
        }
        String sortField = sort == null || sort.isBlank() ? "updatedAt" : sort.trim();
        boolean asc = "asc".equalsIgnoreCase(order);
        rows.sort((a, b) -> {
            int cmp;
            switch (sortField) {
                case "title" -> cmp = String.valueOf(a.get("title")).compareToIgnoreCase(String.valueOf(b.get("title")));
                case "createdAt" -> cmp = ((Instant) a.get("createdAt")).compareTo((Instant) b.get("createdAt"));
                default -> cmp = ((Instant) a.get("updatedAt")).compareTo((Instant) b.get("updatedAt"));
            }
            return asc ? cmp : -cmp;
        });
        int from = Math.min(rows.size(), page.offset());
        int to = Math.min(rows.size(), from + page.size());
        return PageResult.of(new ArrayList<>(rows.subList(from, to)), page, rows.size());
    }

    private static String deriveStatusKey(DocumentRecord doc, DocumentRevision latest, DocumentRevision active) {
        DocumentRevision rev = latest != null ? latest : active;
        if (rev == null) {
            return "NONE";
        }
        if ("FAILED".equals(rev.parseStatus()) || "FAILED".equals(rev.status())) {
            return "PARSE_FAILED";
        }
        if ("PARSED".equals(rev.parseStatus()) || "PARSED".equals(rev.status())
                || "CHUNKED".equals(rev.status()) || "BUILT".equals(rev.status())) {
            return doc.indexedAt() != null ? "READY" : "PARSED";
        }
        return "PARSING";
    }

    public List<Chunk> chunksByRevision(String docId, String revisionId, Actor actor) {
        aclService.requireReadDocument(docId, actor);
        DocumentRevision rev = catalog.findRevision(revisionId)
                .orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "文档版本不存在"));
        if (!rev.documentId().equals(docId)) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "revision 不属于该文档");
        }
        return content.findChunksByRevision(revisionId);
    }

    /** 返回某个 revision 还原后的原始文本（解析出的块/表，拿不到时退回存储的字节）。 */
    public Map<String, Object> rawText(String docId, String revisionId, Actor actor) {
        DocumentRecord doc = aclService.requireReadDocument(docId, actor);
        DocumentRevision rev;
        if (revisionId != null && !revisionId.isBlank()) {
            rev = catalog.findRevision(revisionId)
                    .orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "文档版本不存在"));
            if (!rev.documentId().equals(docId)) {
                throw new KbException(ErrorCode.VALIDATION_FAILED, "revision 不属于该文档");
            }
        } else {
            rev = doc.activeRevisionId() == null ? null : catalog.findRevision(doc.activeRevisionId()).orElse(null);
            if (rev == null) {
                rev = catalog.latestRevision(docId).orElse(null);
            }
        }
        String text = null;
        String source = "parsed";
        if (rev != null && rev.parsed() != null) {
            StringBuilder sb = new StringBuilder();
            if (rev.parsed().blocks() != null) {
                for (com.example.kb.domain.ParsedBlock b : rev.parsed().blocks()) {
                    if (b.content() == null || b.content().isBlank()) {
                        continue;
                    }
                    if (!sb.isEmpty()) {
                        sb.append("\n\n");
                    }
                    sb.append(b.content());
                }
            }
            if (rev.parsed().tables() != null) {
                for (com.example.kb.domain.ParsedTable t : rev.parsed().tables()) {
                    if (!sb.isEmpty()) {
                        sb.append("\n\n");
                    }
                    sb.append("[表] ").append(t.sheetName()).append('\n');
                    if (t.columns() != null) {
                        sb.append(String.join("\t", t.columns())).append('\n');
                    }
                    if (t.rows() != null) {
                        for (Map<String, Object> row : t.rows()) {
                            sb.append(t.columns() == null ? String.valueOf(row)
                                    : t.columns().stream().map(c -> String.valueOf(row.getOrDefault(c, ""))).reduce((x, y) -> x + "\t" + y).orElse(""));
                            sb.append('\n');
                        }
                    }
                }
            }
            text = sb.toString();
        }
        if (text == null || text.isEmpty()) {
            try {
                byte[] bytes = storage.get(doc.sourceUri());
                if (bytes != null) {
                    text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                    source = "stored";
                }
            } catch (IOException e) {
                throw new KbException(ErrorCode.STORAGE_UNAVAILABLE, "读取原始文件失败: " + e.getMessage(), e);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("documentId", docId);
        out.put("revisionId", rev == null ? null : rev.id());
        out.put("version", rev == null ? null : rev.version());
        out.put("source", source);
        out.put("text", text == null ? "" : text);
        out.put("pageCount", rev == null ? null : rev.pageCount());
        return out;
    }

    public DocumentDetail get(String docId, Actor actor) {
        DocumentRecord doc = aclService.requireReadDocument(docId, actor);
        DocumentRevision active = doc.activeRevisionId() == null ? null : catalog.findRevision(doc.activeRevisionId()).orElse(null);
        DocumentRevision latest = catalog.latestRevision(docId).orElse(null);
        return new DocumentDetail(doc, active, latest);
    }

    public DocumentRecord update(String docId, String title, List<String> tags, List<AclEntry> acl,
                                 Map<String, Object> metadata, Actor actor) {
        DocumentRecord doc = aclService.requireDocument(docId);
        Kb kb = aclService.requireKb(doc.kbId());
        if (acl != null && !aclService.canAdmin(kb, doc, actor)) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN);
        }
        if (acl == null && !aclService.canWrite(kb, doc, actor)) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN);
        }
        DocumentRecord updated = doc;
        if (acl != null) {
            updated = aclService.changeDocumentAcl(doc, acl, actor);
        }
        String newTitle = title == null || title.isBlank() ? updated.title() : title.trim();
        List<String> newTags = tags == null ? updated.tags() : tags;
        Map<String, Object> newMeta = metadata == null ? updated.metadata() : metadata;
        catalog.updateDocumentMeta(docId, newTitle, newTags, updated.acl(), newMeta, Instant.now());
        cache.invalidateKb(kb.id());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("aclUpdated", acl != null);
        detail.put("title", newTitle);
        audit.success(docId, acl != null ? "ACL_UPDATE" : "UPDATE", detail);
        return catalog.findDocument(docId, false).orElseThrow();
    }

    public DocumentRecord requireWritable(String docId, Actor actor) {
        return aclService.requireWriteDocument(docId, actor);
    }

    @Transactional
    public Map<String, Object> delete(String docId, Actor actor) {
        DocumentRecord doc = aclService.requireWriteDocument(docId, actor);
        Instant now = Instant.now();
        catalog.softDeleteDocument(docId, now);
        outbox.enqueue(docId, "DOC_DELETE", Map.of("docId", docId, "kbId", doc.kbId()));
        cache.invalidateKb(doc.kbId());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("kbId", doc.kbId());
        audit.success(docId, "DELETE", detail);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deleted", true);
        result.put("documentId", docId);
        result.put("outboxEvent", "DOC_DELETE");
        return result;
    }

    public PageResult<DocumentRevision> listRevisions(String docId, Actor actor, PageQuery page) {
        aclService.requireReadDocument(docId, actor);
        List<DocumentRevision> all = catalog.listRevisions(docId);
        int from = Math.min(all.size(), page.offset());
        int to = Math.min(all.size(), from + page.size());
        return PageResult.of(all.subList(from, to), page, all.size());
    }

    public List<Chunk> chunks(String docId, Actor actor) {
        DocumentRecord doc = aclService.requireReadDocument(docId, actor);
        String revisionId = doc.activeRevisionId();
        if (revisionId == null) {
            revisionId = catalog.latestRevision(docId).map(DocumentRevision::id).orElse(null);
        }
        if (revisionId == null) {
            return List.of();
        }
        return content.findChunksByRevision(revisionId);
    }

    /** 对已有 revision 重新解析（例如 PARSE_FAIL 审核通过后），不新建 revision。 */
    public ParseService.ParseOutcome reparse(String docId, String revisionId, Actor actor) {
        DocumentRecord doc = aclService.requireWriteDocument(docId, actor);
        DocumentRevision rev = catalog.findRevision(revisionId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "文档版本不存在"));
        if (!rev.documentId().equals(docId)) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "revision 不属于该文档");
        }
        byte[] bytes;
        try {
            bytes = storage.get(doc.sourceUri());
        } catch (IOException e) {
            throw new KbException(ErrorCode.STORAGE_UNAVAILABLE, "读取原始文件失败: " + e.getMessage(), e);
        }
        if (bytes == null) {
            throw new KbException(ErrorCode.STORAGE_UNAVAILABLE, "原始文件不存在，无法重新解析");
        }
        com.example.kb.domain.DocumentType type = com.example.kb.domain.DocumentType.fromName(doc.fileType());
        if (type == null) {
            type = com.example.kb.domain.DocumentType.fromExtension(doc.sourceName());
        }
        if (type == null) {
            throw new KbException(ErrorCode.INGEST_UNSUPPORTED_TYPE, "无法识别文档类型");
        }
        catalog.resetRevisionForReparse(rev.id(), Instant.now());
        ParseService.ParseOutcome outcome = parseService.parse(doc, rev, bytes, doc.sourceName(), type);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("revisionId", rev.id());
        detail.put("parseStatus", outcome.parseStatus());
        detail.put("failureReason", outcome.failureReason());
        if ("FAILED".equals(outcome.parseStatus())) {
            audit.failure(docId, "REPARSE", outcome.failureReason(), detail);
        } else {
            audit.success(docId, "REPARSE", detail);
        }
        return outcome;
    }

    public byte[] sourceBytes(DocumentRecord doc) {
        try {
            return storage.get(doc.sourceUri());
        } catch (IOException e) {
            throw new KbException(ErrorCode.STORAGE_UNAVAILABLE, "无法读取原始文件: " + e.getMessage(), e);
        }
    }
}
