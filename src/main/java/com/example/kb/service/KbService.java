package com.example.kb.service;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.Ids;
import com.example.kb.common.Json;
import com.example.kb.common.KbException;
import com.example.kb.common.PageQuery;
import com.example.kb.common.PageResult;
import com.example.kb.domain.AclEntry;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.Kb;
import com.example.kb.domain.Permission;
import com.example.kb.domain.PrincipalType;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.build.BuildService;
import com.example.kb.domain.Deployment;
import com.example.kb.domain.Snapshot;
import com.example.kb.index.consistency.OutboxDispatcher;
import com.example.kb.index.vector.PgVectorIndex;
import com.example.kb.release.DeploymentService;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.OutboxRepository;
import com.example.kb.repository.ReleaseRepository;
import com.example.kb.retrieval.QueryCache;
import org.springframework.beans.factory.annotation.Autowired;
import com.example.kb.security.AclEvaluator;
import com.example.kb.security.AclService;
import com.example.kb.security.AuditService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 知识空间管理（D-01、D-14、S-07）。 */
@Service
public class KbService {

    private final CatalogRepository catalog;
    private final AclService aclService;
    private final AuditService audit;
    private final OutboxRepository outbox;
    private final OutboxDispatcher dispatcher;
    private final BuildRepository builds;
    private final ReleaseRepository release;
    private final DeploymentService deploymentService;
    private final QueryCache cache;

    public KbService(CatalogRepository catalog, AclService aclService, AuditService audit, OutboxRepository outbox) {
        this(catalog, aclService, audit, outbox, null, null, null, null, null);
    }

    @Autowired
    public KbService(CatalogRepository catalog, AclService aclService, AuditService audit, OutboxRepository outbox,
                     OutboxDispatcher dispatcher, BuildRepository builds, ReleaseRepository release,
                     DeploymentService deploymentService, QueryCache cache) {
        this.catalog = catalog;
        this.aclService = aclService;
        this.audit = audit;
        this.outbox = outbox;
        this.dispatcher = dispatcher;
        this.builds = builds;
        this.release = release;
        this.deploymentService = deploymentService;
        this.cache = cache;
    }

    private static final java.util.Set<String> STRATEGIES = java.util.Set.of(
            "FIXED_WINDOW", "SEMANTIC", "STRUCTURAL_CLAUSE", "PARENT_CHILD", "RECURSIVE_SECTION", "ROW_RECORD");
    private static final java.util.Set<String> CHUNK_CONFIG_KEYS = java.util.Set.of(
            "windowTokens", "overlapRatio", "maxTokens", "parentChildEnabled", "semanticThreshold", "minChars");

    private static String normalizeStrategy(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String upper = value.trim().toUpperCase(java.util.Locale.ROOT);
        if (!STRATEGIES.contains(upper)) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "不支持的切分策略: " + value);
        }
        return upper;
    }

    private static Map<String, Object> validateChunkConfig(Map<String, Object> raw) {
        if (raw == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : raw.entrySet()) {
            String key = e.getKey();
            Object value = e.getValue();
            if (!CHUNK_CONFIG_KEYS.contains(key)) {
                throw new KbException(ErrorCode.VALIDATION_FAILED, "不支持的 chunkConfig 字段: " + key);
            }
            if (value == null) {
                continue;
            }
            switch (key) {
                case "windowTokens" -> {
                    int v = intInRange(key, value, 50, 2000);
                    out.put(key, v);
                }
                case "maxTokens" -> {
                    int v = intInRange(key, value, 100, 4000);
                    out.put(key, v);
                }
                case "minChars" -> {
                    int v = intInRange(key, value, 1, 200);
                    out.put(key, v);
                }
                case "overlapRatio" -> {
                    double v = doubleInRange(key, value, 0.0, 0.5);
                    out.put(key, v);
                }
                case "semanticThreshold" -> {
                    double v = doubleInRange(key, value, 0.0, 1.0);
                    out.put(key, v);
                }
                case "parentChildEnabled" -> {
                    if (!(value instanceof Boolean b)) {
                        throw new KbException(ErrorCode.VALIDATION_FAILED, "chunkConfig.parentChildEnabled 必须是布尔值");
                    }
                    out.put(key, b);
                }
                default -> throw new KbException(ErrorCode.VALIDATION_FAILED, "不支持的 chunkConfig 字段: " + key);
            }
        }
        return out;
    }

    private static int intInRange(String key, Object value, int min, int max) {
        if (!(value instanceof Number n) || n.doubleValue() != Math.rint(n.doubleValue())) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "chunkConfig." + key + " 必须是整数");
        }
        int v = n.intValue();
        if (v < min || v > max) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "chunkConfig." + key + " 必须在 " + min + "~" + max + " 之间");
        }
        return v;
    }

    private static double doubleInRange(String key, Object value, double min, double max) {
        if (!(value instanceof Number n)) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "chunkConfig." + key + " 必须是数字");
        }
        double v = n.doubleValue();
        if (Double.isNaN(v) || v < min || v > max) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "chunkConfig." + key + " 必须在 " + min + "~" + max + " 之间");
        }
        return v;
    }

    public Kb create(String name, String defaultStrategy, Map<String, Object> chunkConfig, Actor actor) {
        return create(name, null, defaultStrategy, chunkConfig, actor);
    }

    public Kb create(String name, String description, String defaultStrategy, Map<String, Object> chunkConfig, Actor actor) {
        if (name == null || name.isBlank()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "name 不能为空");
        }
        catalog.ensureUser(actor.userId(), actor.userId());
        String trimmed = name.trim();
        if (trimmed.length() > 200) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "name 长度不能超过 200 个字符");
        }
        if (description != null && description.trim().length() > 500) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "description 长度不能超过 500 个字符");
        }
        String strategy = normalizeStrategy(defaultStrategy);
        Map<String, Object> config = validateChunkConfig(chunkConfig);
        catalog.findKbByNameAndOwner(actor.userId(), trimmed).ifPresent(k -> {
            throw new KbException(ErrorCode.RESOURCE_CONFLICT, "同一 owner 下知识空间名称已存在");
        });
        Instant now = Instant.now();
        String id = Ids.newId();
        List<AclEntry> ownerAcl = List.of(new AclEntry(PrincipalType.USER, actor.userId(), Permission.ADMIN));
        String desc = description == null || description.isBlank() ? null : description.trim();
        Kb kb = new Kb(id, trimmed, actor.userId(), ownerAcl, strategy, config, desc, now, now);
        catalog.insertKb(kb);
        catalog.replaceAcl("KB", id, ownerAcl);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("type", "KB");
        detail.put("name", trimmed);
        if (desc != null) {
            detail.put("description", desc);
        }
        audit.success(null, "CREATE", detail);
        return kb;
    }

    public Kb get(String kbId, Actor actor) {
        return aclService.requireReadKb(kbId, actor);
    }

    public PageResult<Kb> list(Actor actor, PageQuery page) {
        return list(actor, page, null);
    }

    public PageResult<Kb> list(Actor actor, PageQuery page, String keyword) {
        String q = keyword == null ? "" : keyword.trim().toLowerCase();
        List<Kb> visible = new ArrayList<>();
        for (Kb kb : catalog.listKbs()) {
            if (!aclService.canRead(kb, null, actor)) {
                continue;
            }
            if (!q.isEmpty()) {
                String name = kb.name() == null ? "" : kb.name().toLowerCase();
                String desc = kb.description() == null ? "" : kb.description().toLowerCase();
                if (!name.contains(q) && !desc.contains(q) && !kb.id().toLowerCase().contains(q)) {
                    continue;
                }
            }
            visible.add(kb);
        }
        int from = Math.min(visible.size(), page.offset());
        int to = Math.min(visible.size(), from + page.size());
        return PageResult.of(visible.subList(from, to), page, visible.size());
    }

    public Kb update(String kbId, String name, String defaultStrategy, Map<String, Object> chunkConfig, Actor actor) {
        return update(kbId, name, null, defaultStrategy, chunkConfig, actor);
    }

    public Kb update(String kbId, String name, String description, String defaultStrategy,
                     Map<String, Object> chunkConfig, Actor actor) {
        Kb kb = aclService.requireAdminKb(kbId, actor);
        String newName = name == null || name.isBlank() ? kb.name() : name.trim();
        if (newName.length() > 200) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "name 长度不能超过 200 个字符");
        }
        if (description != null && description.trim().length() > 500) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "description 长度不能超过 500 个字符");
        }
        String strategy = defaultStrategy == null ? kb.defaultStrategy() : normalizeStrategy(defaultStrategy);
        Map<String, Object> config = chunkConfig == null ? kb.chunkConfig() : validateChunkConfig(chunkConfig);
        if (!newName.equals(kb.name())) {
            catalog.findKbByNameAndOwner(kb.ownerId(), newName).ifPresent(other -> {
                if (!other.id().equals(kbId)) {
                    throw new KbException(ErrorCode.RESOURCE_CONFLICT, "同一 owner 下知识空间名称已存在");
                }
            });
        }
        String newDesc = description == null ? kb.description() : (description.isBlank() ? null : description.trim());
        Kb updated = new Kb(kb.id(), newName, kb.ownerId(), kb.acl(),
                strategy, config, newDesc, kb.createdAt(), Instant.now());
        catalog.updateKb(updated);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("type", "KB");
        detail.put("name", newName);
        detail.put("description", newDesc);
        audit.success(null, "UPDATE", detail);
        return updated;
    }

    @Transactional
    public Map<String, Object> delete(String kbId, boolean cascade, Actor actor) {
        return delete(kbId, cascade, null, actor);
    }

    @Transactional
    public Map<String, Object> delete(String kbId, boolean cascade, String reason, Actor actor) {
        Kb kb = aclService.requireAdminKb(kbId, actor);
        List<DocumentRecord> docs = catalog.listDocumentsByKb(kbId, false);
        if (!docs.isEmpty() && !cascade) {
            throw new KbException(ErrorCode.RESOURCE_CONFLICT, "知识空间下仍有文档，拒绝删除（可配置级联软删）");
        }
        Instant now = Instant.now();
        for (DocumentRecord doc : docs) {
            catalog.softDeleteDocument(doc.id(), now);
            String eventId = outbox.enqueue(doc.id(), "DOC_DELETE", Map.of("docId", doc.id(), "kbId", kbId));
            if (dispatcher != null) {
                dispatcher.dispatchEvent(eventId);
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("cascadeFromKb", kbId);
            if (reason != null && !reason.isBlank()) {
                detail.put("reason", reason.trim());
            }
            audit.success(doc.id(), "DELETE", detail);
        }
        catalog.softDeleteKb(kbId, now);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("type", "KB");
        detail.put("cascade", cascade);
        detail.put("deletedDocuments", docs.size());
        if (reason != null && !reason.isBlank()) {
            detail.put("reason", reason.trim());
        }
        audit.success(null, "DELETE", detail);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deleted", true);
        result.put("cascadedDocuments", docs.size());
        if (reason != null && !reason.isBlank()) {
            result.put("reason", reason.trim());
        }
        return result;
    }

    /** 列出操作人可见的软删除知识空间（owner 或管理员角色）。 */
    public List<Map<String, Object>> listDeleted(Actor actor) {
        boolean admin = actor.roles() != null && actor.roles().stream().anyMatch(r -> "admin".equalsIgnoreCase(r));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Kb kb : catalog.listDeletedKbs()) {
            if (!admin && !kb.ownerId().equals(actor.userId())) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", kb.id());
            m.put("name", kb.name());
            m.put("ownerId", kb.ownerId());
            m.put("description", kb.description());
            m.put("defaultStrategy", kb.defaultStrategy());
            m.put("chunkConfig", kb.chunkConfig());
            m.put("acl", kb.acl());
            m.put("createdAt", kb.createdAt());
            m.put("updatedAt", kb.updatedAt());
            m.put("deleted", true);
            out.add(m);
        }
        return out;
    }

    @Transactional
    public Map<String, Object> restore(String kbId, Actor actor) {
        Kb kb = catalog.findKbIncludingDeleted(kbId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "知识空间不存在"));
        boolean admin = actor.roles() != null && actor.roles().stream().anyMatch(r -> "admin".equalsIgnoreCase(r));
        if (!admin && !kb.ownerId().equals(actor.userId())) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN, "无权恢复该知识空间");
        }
        catalog.findKbByNameAndOwner(kb.ownerId(), kb.name()).ifPresent(other -> {
            if (!other.id().equals(kbId)) {
                throw new KbException(ErrorCode.RESOURCE_CONFLICT, "同一 owner 下已存在同名知识空间，无法恢复");
            }
        });
        Instant now = Instant.now();
        catalog.restoreKb(kbId, now);
        int restoredDocs = catalog.restoreDocumentsByKb(kbId, now);
        String rebuiltSnapshotId = null;
        String reactivatedDeploymentId = null;
        if (dispatcher != null && builds != null && release != null) {
            Deployment active = release.currentActive(kbId).orElse(null);
            Snapshot target = active != null ? builds.findSnapshot(active.snapshotId()).orElse(null)
                    : builds.latestValidSnapshot(kbId).orElse(null);
            if (target != null) {
                rebuiltSnapshotId = target.id();
                String indexEvent = outbox.enqueue(kbId + "|" + target.id(), "INDEX_BUILD",
                        Map.of("kbId", kbId, "snapshotId", target.id()));
                dispatcher.dispatchEvent(indexEvent);
                String graphEvent = outbox.enqueue(kbId + "|" + target.id(), "GRAPH_REBUILD",
                        Map.of("kbId", kbId, "snapshotId", target.id()));
                dispatcher.dispatchEvent(graphEvent);
                if (active != null) {
                    release.upsertAlias(PgVectorIndex.aliasName(kbId), "VECTOR", PgVectorIndex.tableName(kbId, target.id()));
                    String aliasEvent = outbox.enqueue(kbId, "ES_ALIAS_SWITCH",
                            Map.of("kbId", kbId, "snapshotId", target.id()));
                    dispatcher.dispatchEvent(aliasEvent);
                    if (cache != null) {
                        cache.invalidateKb(kbId);
                    }
                    reactivatedDeploymentId = active.id();
                } else if (deploymentService != null && ("VALIDATED".equals(target.status())
                        || "PUBLISHED".equals(target.status()) || "ROLLED_BACK".equals(target.status()))) {
                    try {
                        Deployment published = deploymentService.publish(kbId, target.id(), null, false, actor);
                        reactivatedDeploymentId = published.id();
                    } catch (RuntimeException e) {
                        detailRestoreFailure(e);
                    }
                }
            }
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("type", "KB");
        detail.put("restored", true);
        detail.put("restoredDocuments", restoredDocs);
        detail.put("rebuiltSnapshotId", rebuiltSnapshotId);
        detail.put("reactivatedDeploymentId", reactivatedDeploymentId);
        audit.success(null, "RESTORE", detail);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("restored", true);
        result.put("id", kbId);
        result.put("restoredDocuments", restoredDocs);
        result.put("rebuiltSnapshotId", rebuiltSnapshotId);
        result.put("reactivatedDeploymentId", reactivatedDeploymentId);
        return result;
    }

    private void detailRestoreFailure(RuntimeException e) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("type", "KB");
        detail.put("restorePublishFailed", true);
        detail.put("error", e.getMessage());
        audit.failure(null, "RESTORE", "restore index reactivation failed", detail);
    }

    /** 一次调用拿到所有可见知识库的文档数（避免知识库卡片各发一次请求）。 */
    public Map<String, Long> documentCounts(Actor actor) {
        Map<String, Long> counts = catalog.countActiveDocumentsByKb();
        Map<String, Long> out = new LinkedHashMap<>();
        for (Kb kb : catalog.listKbs()) {
            if (aclService.canRead(kb, null, actor)) {
                out.put(kb.id(), counts.getOrDefault(kb.id(), 0L));
            }
        }
        return out;
    }

    /** 成员管理辅助：列出/新增或更新/删除单条知识库 ACL，并通过 AclService 物化。 */
    public List<Map<String, Object>> listMembers(String kbId, Actor actor) {
        Kb kb = aclService.requireReadKb(kbId, actor);
        List<Map<String, Object>> out = new ArrayList<>();
        for (AclEntry e : aclService.materializedKbAcl(kb)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("principalType", e.principalType().name());
            m.put("principalId", e.principalId());
            m.put("permission", e.permission().name());
            m.put("owner", e.principalType() == PrincipalType.USER && e.principalId().equals(kb.ownerId()));
            out.add(m);
        }
        return out;
    }

    public List<Map<String, Object>> addMember(String kbId, String principalType, String principalId,
                                               String permission, Actor actor) {
        aclService.requireAdminKb(kbId, actor);
        if (principalType == null || principalId == null || principalId.isBlank() || permission == null) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "principalType / principalId / permission 不能为空");
        }
        PrincipalType pt;
        Permission perm;
        try {
            pt = PrincipalType.valueOf(principalType.trim().toUpperCase());
            perm = Permission.valueOf(permission.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "非法 principalType 或 permission");
        }
        String pid = principalId.trim();
        if (pt == PrincipalType.USER) {
            catalog.ensureUser(pid, pid);
        }
        List<AclEntry> entries = new ArrayList<>(catalog.findAcl("KB", kbId));
        entries.removeIf(e -> e.principalType() == pt && e.principalId().equals(pid));
        entries.add(new AclEntry(pt, pid, perm));
        Kb updated = aclService.changeKbAcl(kbId, entries, actor);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("principalType", pt.name());
        detail.put("principalId", pid);
        detail.put("permission", perm.name());
        audit.success(null, "ACL_UPDATE", detail);
        return listMembers(updated.id(), actor);
    }

    public List<Map<String, Object>> removeMember(String kbId, String principalType, String principalId, Actor actor) {
        aclService.requireAdminKb(kbId, actor);
        PrincipalType pt;
        try {
            pt = PrincipalType.valueOf(principalType.trim().toUpperCase());
        } catch (Exception e) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "非法 principalType");
        }
        List<AclEntry> entries = new ArrayList<>(catalog.findAcl("KB", kbId));
        boolean removed = entries.removeIf(e -> e.principalType() == pt && e.principalId().equals(principalId));
        if (!removed) {
            throw new KbException(ErrorCode.RESOURCE_NOT_FOUND, "成员不存在");
        }
        Kb updated = aclService.changeKbAcl(kbId, entries, actor);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("principalType", pt.name());
        detail.put("principalId", principalId);
        audit.success(null, "ACL_UPDATE", detail);
        return listMembers(updated.id(), actor);
    }

    public Kb setAcl(String kbId, List<AclEntry> entries, Actor actor) {
        if (entries == null) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "acl 不能为空");
        }
        Kb updated = aclService.changeKbAcl(kbId, entries, actor);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("type", "KB");
        detail.put("acl", Json.toJson(updated.acl()));
        audit.success(null, "ACL_UPDATE", detail);
        return updated;
    }
}
