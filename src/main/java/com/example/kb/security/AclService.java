package com.example.kb.security;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.Ids;
import com.example.kb.common.Json;
import com.example.kb.common.KbException;
import com.example.kb.domain.AclEntry;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.Kb;
import com.example.kb.domain.Permission;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.OutboxRepository;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 基于数据库的 ACL 编排；纯规则在 {@link AclEvaluator} 里。 */
@Service
public class AclService {

    private final CatalogRepository catalog;
    private final ContentRepository content;
    private final OutboxRepository outbox;
    private final com.example.kb.retrieval.QueryCache cache;

    public AclService(CatalogRepository catalog, ContentRepository content, OutboxRepository outbox,
                      com.example.kb.retrieval.QueryCache cache) {
        this.catalog = catalog;
        this.content = content;
        this.outbox = outbox;
        this.cache = cache;
    }

    public Kb requireKb(String kbId) {
        return catalog.findKb(kbId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "知识空间不存在"));
    }

    public DocumentRecord requireDocument(String docId) {
        return catalog.findDocument(docId, false).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "文档不存在"));
    }

    public List<AclEntry> materializedKbAcl(Kb kb) {
        return AclEvaluator.materializeKb(kb.ownerId(), catalog.findAcl("KB", kb.id()));
    }

    public List<AclEntry> effectiveDocumentAcl(Kb kb, DocumentRecord doc) {
        return AclEvaluator.effectiveDocumentAcl(kb.ownerId(), catalog.findAcl("KB", kb.id()),
                catalog.findAcl("DOCUMENT", doc.id()));
    }

    public boolean canRead(Kb kb, DocumentRecord doc, Actor actor) {
        List<AclEntry> acl = doc == null ? materializedKbAcl(kb) : effectiveDocumentAcl(kb, doc);
        return AclEvaluator.hasPermission(actor, kb.ownerId(), acl, Permission.READ);
    }

    public boolean canWrite(Kb kb, DocumentRecord doc, Actor actor) {
        List<AclEntry> acl = doc == null ? materializedKbAcl(kb) : effectiveDocumentAcl(kb, doc);
        return AclEvaluator.hasPermission(actor, kb.ownerId(), acl, Permission.WRITE);
    }

    public boolean canAdmin(Kb kb, DocumentRecord doc, Actor actor) {
        List<AclEntry> acl = doc == null ? materializedKbAcl(kb) : effectiveDocumentAcl(kb, doc);
        return AclEvaluator.hasPermission(actor, kb.ownerId(), acl, Permission.ADMIN);
    }

    public Kb requireReadKb(String kbId, Actor actor) {
        Kb kb = requireKb(kbId);
        if (!canRead(kb, null, actor)) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN);
        }
        return kb;
    }

    public Kb requireWriteKb(String kbId, Actor actor) {
        Kb kb = requireKb(kbId);
        if (!canWrite(kb, null, actor)) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN);
        }
        return kb;
    }

    public Kb requireAdminKb(String kbId, Actor actor) {
        Kb kb = requireKb(kbId);
        if (!canAdmin(kb, null, actor)) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN);
        }
        return kb;
    }

    public DocumentRecord requireReadDocument(String docId, Actor actor) {
        DocumentRecord doc = requireDocument(docId);
        Kb kb = requireKb(doc.kbId());
        if (!canRead(kb, doc, actor)) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN);
        }
        return doc;
    }

    public DocumentRecord requireWriteDocument(String docId, Actor actor) {
        DocumentRecord doc = requireDocument(docId);
        Kb kb = requireKb(doc.kbId());
        if (!canWrite(kb, doc, actor)) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN);
        }
        return doc;
    }

    /**
     * D-14 / H-14：ACL 变更在同一个事务里写 acl_entry、物化副本、chunk.acl 和 outbox 事件。
     */
    @Transactional
    public Kb changeKbAcl(String kbId, List<AclEntry> entries, Actor actor) {
        Kb kb = requireAdminKb(kbId, actor);
        catalog.replaceAcl("KB", kbId, entries);
        List<AclEntry> materialized = AclEvaluator.materializeKb(kb.ownerId(), catalog.findAcl("KB", kbId));
        java.time.Instant now = java.time.Instant.now();
        Kb updated = new Kb(kb.id(), kb.name(), kb.ownerId(), materialized, kb.defaultStrategy(), kb.chunkConfig(), kb.description(), kb.createdAt(), now);
        catalog.updateKb(updated);
        for (DocumentRecord doc : catalog.listDocumentsByKb(kbId, false)) {
            syncDocumentAcl(kb, doc, materialized, actor);
        }
        cache.invalidateKb(kbId);
        return updated;
    }

    @Transactional
    public DocumentRecord changeDocumentAcl(DocumentRecord doc, List<AclEntry> entries, Actor actor) {
        Kb kb = requireKb(doc.kbId());
        if (!canAdmin(kb, doc, actor)) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN);
        }
        catalog.replaceAcl("DOCUMENT", doc.id(), entries);
        List<AclEntry> kbAcl = catalog.findAcl("KB", kb.id());
        List<AclEntry> effective = AclEvaluator.effectiveDocumentAcl(kb.ownerId(), kbAcl, entries);
        java.time.Instant now = java.time.Instant.now();
        catalog.updateDocumentAcl(doc.id(), effective, now);
        int chunks = content.updateChunkAclByDocument(doc.id(), effective);
        String payload = Json.toJson(effective);
        outbox.enqueue(doc.id(), "ACL_SYNC", Map.of("docId", doc.id(), "kbId", kb.id(), "acl", payload));
        cache.invalidateKb(kb.id());
        return catalog.findDocument(doc.id(), false).orElse(doc);
    }

    private void syncDocumentAcl(Kb kb, DocumentRecord doc, List<AclEntry> materializedKbAcl, Actor actor) {
        List<AclEntry> docEntries = catalog.findAcl("DOCUMENT", doc.id());
        List<AclEntry> effective = AclEvaluator.effectiveDocumentAcl(kb.ownerId(), materializedKbAcl, docEntries);
        catalog.updateDocumentAcl(doc.id(), effective, java.time.Instant.now());
        content.updateChunkAclByDocument(doc.id(), effective);
        outbox.enqueue(doc.id(), "ACL_SYNC", Map.of("docId", doc.id(), "kbId", kb.id(), "acl", Json.toJson(effective)));
    }

    public static String newId() {
        return Ids.newId();
    }
}
