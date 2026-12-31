package com.example.kb.ingest;

import com.example.kb.common.Actor;
import com.example.kb.common.Ids;
import com.example.kb.common.KbException;
import com.example.kb.domain.AclEntry;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.DocumentRevision;
import com.example.kb.domain.DocumentType;
import com.example.kb.domain.Kb;
import com.example.kb.ingest.storage.ObjectStorage;
import com.example.kb.ingest.validate.UploadGate;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.security.AclEvaluator;
import com.example.kb.security.AclService;
import com.example.kb.security.AuditService;
import com.example.kb.security.ContentScanner;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** 上传编排（D-02、D-03、D-13）：校验、保存原文件、创建文档和 revision 并解析。 */
@Service
public class UploadService {

    private final CatalogRepository catalog;
    private final AclService aclService;
    private final UploadGate uploadGate;
    private final ContentScanner scanner;
    private final ObjectStorage storage;
    private final ParseService parseService;
    private final AuditService audit;

    public UploadService(CatalogRepository catalog, AclService aclService, UploadGate uploadGate, ContentScanner scanner,
                         ObjectStorage storage, ParseService parseService, AuditService audit) {
        this.catalog = catalog;
        this.aclService = aclService;
        this.uploadGate = uploadGate;
        this.scanner = scanner;
        this.storage = storage;
        this.parseService = parseService;
        this.audit = audit;
    }

    public record UploadResult(String documentId, String revisionId, int version, String parseStatus,
                               String failureReason, String errorCode, Integer pageCount,
                               Map<String, Object> ocrMeta, List<String> degradeActions, List<Integer> missingPages,
                               String reviewTaskId, String title) {
    }

    public UploadResult upload(String kbId, String filename, byte[] bytes, String title, List<String> tags, Actor actor) {
        Map<String, Object> auditDetail = new LinkedHashMap<>();
        auditDetail.put("fileName", filename);
        auditDetail.put("kbId", kbId);
        try {
            catalog.ensureUser(actor.userId(), actor.userId());
            Kb kb = aclService.requireWriteKb(kbId, actor);
            scanner.validateFilename(filename);
            DocumentType type = uploadGate.validate(filename, bytes);
            scanner.scanContent(filename, type, bytes);

            String docId = Ids.newId();
            String revisionId = Ids.newId();
            Instant now = Instant.now();
            String sourceUri = storage.put("kb/" + kbId + "/" + docId + "/v1-" + filename, bytes);
            List<AclEntry> effectiveAcl = AclEvaluator.effectiveDocumentAcl(kb.ownerId(), catalog.findAcl("KB", kbId), List.of());
            String docTitle = title == null || title.isBlank() ? stripExtension(filename) : title.trim();
            List<String> docTags = tags == null ? List.of() : tags;
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("fileName", filename);
            metadata.put("fileSize", bytes.length);
            metadata.put("detectedType", type.name());
            DocumentRecord doc = new DocumentRecord(docId, kbId, docTitle, sourceUri, filename, type.name(), docTags,
                    effectiveAcl, null, null, actor.userId(), now, now, null, null, null, metadata);
            catalog.insertDocument(doc);
            DocumentRevision rev = new DocumentRevision(revisionId, docId, 1, "DRAFT", actor.userId(), now, now,
                    null, null, null, null, null);
            catalog.insertRevision(rev);

            ParseService.ParseOutcome outcome = parseService.parse(doc, rev, bytes, filename, type);
            auditDetail.put("documentId", docId);
            auditDetail.put("revisionId", revisionId);
            auditDetail.put("parseStatus", outcome.parseStatus());
            if ("FAILED".equals(outcome.parseStatus())) {
                audit.failure(docId, "CREATE", outcome.failureReason(), auditDetail);
            } else {
                audit.success(docId, "CREATE", auditDetail);
            }
            return new UploadResult(docId, revisionId, 1, outcome.parseStatus(), outcome.failureReason(), outcome.errorCode(),
                    outcome.pageCount(), outcome.ocrMeta(), outcome.degradeActions(), outcome.missingPages(),
                    outcome.reviewTaskId(), docTitle);
        } catch (KbException e) {
            audit.failure(null, "CREATE", e, auditDetail);
            throw e;
        } catch (RuntimeException e) {
            audit.failure(null, "CREATE", e, auditDetail);
            throw e;
        }
    }

    public UploadResult uploadNewVersion(String docId, String filename, byte[] bytes, Actor actor) {
        Map<String, Object> auditDetail = new LinkedHashMap<>();
        auditDetail.put("fileName", filename);
        auditDetail.put("documentId", docId);
        try {
            catalog.ensureUser(actor.userId(), actor.userId());
            DocumentRecord doc = aclService.requireWriteDocument(docId, actor);
            scanner.validateFilename(filename);
            DocumentType type = uploadGate.validate(filename, bytes);
            scanner.scanContent(filename, type, bytes);
            int version = catalog.nextRevisionVersion(docId);
            String revisionId = Ids.newId();
            Instant now = Instant.now();
            String sourceUri = storage.put("kb/" + doc.kbId() + "/" + docId + "/v" + version + "-" + filename, bytes);
            Map<String, Object> metadata = new LinkedHashMap<>(doc.metadata() == null ? Map.of() : doc.metadata());
            metadata.put("fileName", filename);
            metadata.put("fileSize", bytes.length);
            metadata.put("detectedType", type.name());
            DocumentRecord updatedDoc = new DocumentRecord(doc.id(), doc.kbId(), doc.title(), sourceUri, filename,
                    type.name(), doc.tags(), doc.acl(), doc.activeRevisionId(), doc.deletedAt(), doc.createdBy(),
                    doc.createdAt(), now, doc.indexedAt(), doc.indexRevisionId(), doc.indexSnapshotId(), metadata);
            catalog.updateDocumentMeta(docId, doc.title(), doc.tags(), doc.acl(), metadata, now);
            // source_uri/source_name/file_type 与元数据一起更新，保证重建时用的是最新文件
            updateSource(docId, sourceUri, filename, type.name());
            DocumentRevision rev = new DocumentRevision(revisionId, docId, version, "DRAFT", actor.userId(), now, now,
                    null, null, null, null, null);
            catalog.insertRevision(rev);
            ParseService.ParseOutcome outcome = parseService.parse(updatedDoc, rev, bytes, filename, type);
            auditDetail.put("revisionId", revisionId);
            auditDetail.put("version", version);
            auditDetail.put("parseStatus", outcome.parseStatus());
            if ("FAILED".equals(outcome.parseStatus())) {
                audit.failure(docId, "UPDATE", outcome.failureReason(), auditDetail);
            } else {
                audit.success(docId, "UPDATE", auditDetail);
            }
            return new UploadResult(docId, revisionId, version, outcome.parseStatus(), outcome.failureReason(),
                    outcome.errorCode(), outcome.pageCount(), outcome.ocrMeta(), outcome.degradeActions(),
                    outcome.missingPages(), outcome.reviewTaskId(), doc.title());
        } catch (KbException e) {
            audit.failure(docId, "UPDATE", e, auditDetail);
            throw e;
        } catch (RuntimeException e) {
            audit.failure(docId, "UPDATE", e, auditDetail);
            throw e;
        }
    }

    private void updateSource(String docId, String sourceUri, String filename, String fileType) {
        // updateSource 刻意做得很窄：只改来源列，不碰 active_revision_id（D-13）
        catalog.updateDocumentSource(docId, sourceUri, filename, fileType);
    }

    static String stripExtension(String filename) {
        if (filename == null) {
            return "document";
        }
        int idx = filename.lastIndexOf('.');
        return idx > 0 ? filename.substring(0, idx) : filename;
    }
}
