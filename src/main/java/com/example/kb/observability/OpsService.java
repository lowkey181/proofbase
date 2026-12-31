package com.example.kb.observability;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.common.PageQuery;
import com.example.kb.common.PageResult;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.Kb;
import com.example.kb.domain.DocumentRevision;
import com.example.kb.domain.RelationRecord;
import com.example.kb.domain.RelationType;
import com.example.kb.domain.ReviewTaskRecord;
import com.example.kb.domain.Snapshot;
import com.example.kb.graph.EntityService;
import com.example.kb.index.consistency.OutboxDispatcher;
import com.example.kb.index.consistency.Reconciler;
import com.example.kb.index.consistency.OutboxService;
import com.example.kb.ingest.ParseService;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.GraphRepository;
import com.example.kb.repository.OpsRepository;
import com.example.kb.repository.OutboxRepository;
import com.example.kb.repository.ReleaseRepository;
import com.example.kb.security.AclService;
import com.example.kb.security.AuditService;
import com.example.kb.security.Authz;
import com.example.kb.service.DocumentService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** 运维控制台服务：审核队列（O-05）、死信（O-04）、审计检索（S-08）、对账修复。 */
@Service
public class OpsService {

    private final OpsRepository ops;
    private final OutboxRepository outboxRepo;
    private final GraphRepository graphRepo;
    private final EntityService entityService;
    private final OutboxService outboxService;
    private final OutboxDispatcher dispatcher;
    private final AuditService audit;
    private final CatalogRepository catalog;
    private final DocumentService documentService;
    private final BuildRepository builds;
    private final ReleaseRepository release;
    private final KbProperties props;
    private final AclService aclService;
    private final Reconciler reconciler;

    public OpsService(OpsRepository ops, OutboxRepository outboxRepo, GraphRepository graphRepo,
                      EntityService entityService, OutboxService outboxService, OutboxDispatcher dispatcher,
                      AuditService audit, CatalogRepository catalog, DocumentService documentService,
                      BuildRepository builds, ReleaseRepository release, KbProperties props,
                      AclService aclService, Reconciler reconciler) {
        this.ops = ops;
        this.outboxRepo = outboxRepo;
        this.graphRepo = graphRepo;
        this.entityService = entityService;
        this.outboxService = outboxService;
        this.dispatcher = dispatcher;
        this.audit = audit;
        this.catalog = catalog;
        this.documentService = documentService;
        this.builds = builds;
        this.release = release;
        this.props = props;
        this.aclService = aclService;
        this.reconciler = reconciler;
    }

    public PageResult<ReviewTaskRecord> listReviewTasks(String status, String type, PageQuery page) {
        List<ReviewTaskRecord> items = ops.listReviews(status, type, page.size(), page.offset());
        return PageResult.of(items, page, ops.countReviews(status, type));
    }

    /** 按知识库过滤的审核列表：管理员看全部，其他人只看自己有写/管理权限的知识库任务。 */
    public PageResult<ReviewTaskRecord> listReviewTasks(String status, String type, PageQuery page, Actor actor) {
        if (Authz.isAdmin(actor)) {
            return listReviewTasks(status, type, page);
        }
        List<ReviewTaskRecord> all = ops.listReviews(status, type, 1000, 0);
        List<ReviewTaskRecord> visible = new ArrayList<>();
        for (ReviewTaskRecord task : all) {
            if (canAccessReview(task, actor)) {
                visible.add(task);
            }
        }
        int from = Math.min(visible.size(), page.offset());
        int to = Math.min(visible.size(), from + page.size());
        return PageResult.of(visible.subList(from, to), page, visible.size());
    }

    private String kbIdOfReview(ReviewTaskRecord task) {
        Map<String, Object> payload = task.payload() == null ? Map.of() : task.payload();
        String payloadKb = str(payload.get("kbId"));
        if (payloadKb != null && !payloadKb.isBlank()) {
            return payloadKb;
        }
        String sourceEntity = str(payload.get("sourceEntityId"));
        if (sourceEntity != null) {
            String kb = graphRepo.findEntity(sourceEntity).map(e -> e.kbId()).orElse(null);
            if (kb != null) {
                return kb;
            }
        }
        String relationId = str(payload.get("relationId"));
        if (relationId != null) {
            String kb = graphRepo.findRelation(relationId).map(r -> r.kbId()).orElse(null);
            if (kb != null) {
                return kb;
            }
        }
        String revisionId = str(payload.get("revisionId"));
        if (revisionId == null && "REVISION".equals(task.targetType())) {
            revisionId = task.targetId();
        }
        if (revisionId != null) {
            DocumentRevision rev = catalog.findRevision(revisionId).orElse(null);
            if (rev != null) {
                return catalog.findDocument(rev.documentId(), true).map(DocumentRecord::kbId).orElse(null);
            }
        }
        String documentId = str(payload.get("documentId"));
        if (documentId != null) {
            return catalog.findDocument(documentId, true).map(DocumentRecord::kbId).orElse(null);
        }
        if ("RELATION".equals(task.targetType())) {
            return graphRepo.findRelation(task.targetId()).map(r -> r.kbId()).orElse(null);
        }
        if ("ENTITY".equals(task.targetType())) {
            return graphRepo.findEntity(task.targetId()).map(e -> e.kbId()).orElse(null);
        }
        if ("DOCUMENT".equals(task.targetType())) {
            return catalog.findDocument(task.targetId(), true).map(DocumentRecord::kbId).orElse(null);
        }
        return null;
    }

    private boolean canAccessReview(ReviewTaskRecord task, Actor actor) {
        if (Authz.isAdmin(actor)) {
            return true;
        }
        String kbId = kbIdOfReview(task);
        if (kbId == null) {
            return false;
        }
        return catalog.findKb(kbId).map(kb -> aclService.canWrite(kb, null, actor)).orElse(false);
    }

    private void requireReviewWrite(ReviewTaskRecord task, Actor actor) {
        if (Authz.isAdmin(actor)) {
            return;
        }
        String kbId = kbIdOfReview(task);
        if (kbId == null) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN, "无法确认复核任务所属知识空间");
        }
        aclService.requireWriteKb(kbId, actor);
    }

    public ReviewTaskRecord resolveReview(String id, String decision, String comment, Actor actor,
                                          String relationType, Boolean reverseDirection, Double confidence) {
        ReviewTaskRecord task = ops.findReview(id).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "复核任务不存在"));
        if ("RESOLVED".equals(task.status())) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "复核任务已处理");
        }
        requireReviewWrite(task, actor);
        String normalized = decision == null ? "" : decision.trim().toUpperCase();
        if (normalized.equals("APPROVE") || normalized.equals("APPROVED")) {
            normalized = "APPROVED";
        } else if (normalized.equals("REJECT") || normalized.equals("REJECTED")) {
            normalized = "REJECTED";
        } else {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "decision 只能为 APPROVE 或 REJECT");
        }
        Instant now = Instant.now();
        Map<String, Object> payload = task.payload() == null ? Map.of() : task.payload();
        Map<String, Object> detail = new LinkedHashMap<>();
        switch (task.type()) {
            case "ENTITY_MERGE" -> {
                if ("APPROVED".equals(normalized)) {
                    String sourceId = str(payload.get("sourceEntityId"));
                    String targetId = str(payload.get("targetEntityId"));
                    if (sourceId != null && targetId != null) {
                        String kbId = graphRepo.findEntity(sourceId).map(e -> e.kbId()).orElse(null);
                        if (kbId != null) {
                            entityService.merge(kbId, sourceId, targetId, actor.userId());
                        }
                    }
                }
            }
            case "GRAPH_RELATION" -> {
                String relationId = str(payload.get("relationId"));
                if (relationId != null) {
                    if ("APPROVED".equals(normalized)) {
                        RelationRecord r = graphRepo.findRelation(relationId).orElse(null);
                        if (r != null) {
                            String type = relationType == null || relationType.isBlank() ? r.type() : relationType.trim().toUpperCase();
                            try {
                                RelationType.valueOf(type);
                            } catch (IllegalArgumentException e) {
                                throw new KbException(ErrorCode.VALIDATION_FAILED, "非法关系类型: " + relationType);
                            }
                            String sourceId = Boolean.TRUE.equals(reverseDirection) ? r.targetId() : r.sourceId();
                            String targetId = Boolean.TRUE.equals(reverseDirection) ? r.sourceId() : r.targetId();
                            double conf = confidence == null ? r.confidence() : Math.max(0.0, Math.min(1.0, confidence));
                            graphRepo.updateRelationCorrection(relationId, sourceId, targetId, type, conf, "FORWARD", "APPROVED", now);
                            RelationRecord corrected = graphRepo.findRelation(relationId).orElse(r);
                            detail.put("relationId", relationId);
                            detail.put("corrected", relationType != null || Boolean.TRUE.equals(reverseDirection) || confidence != null);
                            detail.put("type", corrected.type());
                            detail.put("confidence", corrected.confidence());
                            String eventId = outboxService.enqueue(corrected.id(), "GRAPH_SYNC",
                                    Map.of("kbId", corrected.kbId(), "kind", "relation", "relation", com.example.kb.common.Json.asMap(corrected)));
                            dispatcher.dispatchEvent(eventId);
                        }
                    } else {
                        graphRepo.updateRelationReview(relationId, normalized, now);
                    }
                }
            }
            default -> {
                // PARSE_FAIL / CHUNK_VALIDATION：审核通过的 revision 重新解析或重置后重新分块。
                if ("APPROVED".equals(normalized)) {
                    String revisionId = "REVISION".equals(task.targetType()) ? task.targetId() : str(payload.get("revisionId"));
                    if (revisionId != null) {
                        DocumentRevision rev = catalog.findRevision(revisionId).orElse(null);
                        if (rev != null) {
                            String kind = str(payload.get("kind"));
                            if ("CHUNK_VALIDATION".equals(kind)) {
                                if (rev.parsed() == null) {
                                    throw new KbException(ErrorCode.BUILD_STATE_INVALID, "版本缺少解析结果，无法重新切分");
                                }
                                catalog.updateRevisionStatus(rev.id(), "PARSED", now);
                                detail.put("revisionStatus", "PARSED");
                                detail.put("nextAction", "rebuild");
                            } else {
                                ParseService.ParseOutcome outcome = documentService.reparse(rev.documentId(), rev.id(), actor);
                                detail.put("parseStatus", outcome.parseStatus());
                                detail.put("failureReason", outcome.failureReason());
                                detail.put("degradeActions", outcome.degradeActions());
                                if ("FAILED".equals(outcome.parseStatus())) {
                                    throw new KbException(ErrorCode.BUILD_STAGE_FAILED,
                                            "重新解析失败，复核任务保持待处理: " + outcome.failureReason());
                                }
                            }
                        }
                    }
                }
            }
        }
        ops.resolveReview(id, normalized, actor.userId(), comment, now);
        detail.put("reviewTaskId", id);
        detail.put("type", task.type());
        detail.put("decision", normalized);
        audit.success(task.targetId(), "UPDATE", detail);
        return ops.findReview(id).orElse(task);
    }

    // ---------- 死信 ----------

    public PageResult<Map<String, Object>> listDeadLetters(PageQuery page) {
        List<Map<String, Object>> items = outboxRepo.listDeadLetters(page.size(), page.offset());
        return PageResult.of(items, page, outboxRepo.countDeadLetters());
    }

    /** O-04：按事件类型和归一化后的原因分类统计死信。 */
    public Map<String, Object> deadLetterStats() {
        Map<String, Object> out = new LinkedHashMap<>();
        long total = outboxRepo.countDeadLetters();
        long unresolved = outboxRepo.unresolvedDlqCount();
        Map<String, Long> byEventType = new LinkedHashMap<>();
        Map<String, Long> byCategory = new LinkedHashMap<>();
        List<Map<String, Object>> rows = outboxRepo.listDeadLetters(10000, 0);
        for (Map<String, Object> row : rows) {
            if (row.get("resolved_at") != null) {
                continue;
            }
            String type = row.get("event_type") == null ? "UNKNOWN" : String.valueOf(row.get("event_type"));
            byEventType.merge(type, 1L, Long::sum);
            byCategory.merge(reasonCategory(str(row.get("reason"))), 1L, Long::sum);
        }
        out.put("total", total);
        out.put("unresolved", unresolved);
        out.put("byEventType", byEventType);
        out.put("byReasonCategory", byCategory);
        return out;
    }

    static String reasonCategory(String reason) {
        if (reason == null) {
            return "UNKNOWN";
        }
        String r = reason.toLowerCase(java.util.Locale.ROOT);
        if (r.contains("timeout") || r.contains("timed out")) {
            return "TIMEOUT";
        }
        if (r.contains("http 4") || r.contains("malformed") || r.contains("validation") || r.contains("非法")) {
            return "CLIENT_ERROR";
        }
        if (r.contains("http 5")) {
            return "SERVER_ERROR";
        }
        if (r.contains("connect") || r.contains("connection") || r.contains("不可用") || r.contains("unavailable")
                || r.contains("io error") || r.contains("refused")) {
            return "DEPENDENCY_UNAVAILABLE";
        }
        return "OTHER";
    }

    public Map<String, Object> redriveDeadLetter(String id, Actor actor) {
        Map<String, Object> dl = outboxRepo.findDeadLetter(id).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "死信不存在"));
        if (dl.get("resolved_at") != null) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "死信已处理");
        }
        String eventId = String.valueOf(dl.get("event_id"));
        outboxRepo.resetForRedrive(eventId);
        boolean delivered = dispatcher.dispatchEvent(eventId);
        String eventStatus = outboxRepo.findEvent(eventId).map(e -> String.valueOf(e.get("status"))).orElse("UNKNOWN");
        if (delivered) {
            // 投递成功时分发器也会解决同一事件的未解决记录；这里保留显式的解决标签。
            outboxRepo.resolveDeadLetter(id, "REDRIVEN:" + actor.userId());
        }
        // 仍然失败时事件会异步重试，重复死信会更新同一条未解决记录
        // （唯一部分索引），不会插入重复的死信。可选依赖离线时事件记为 SKIPPED，
        // 由分发器把死信标为已解决。
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("deadLetterId", id);
        detail.put("eventId", eventId);
        detail.put("delivered", delivered);
        detail.put("eventStatus", eventStatus);
        audit.success(null, "UPDATE", detail);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deadLetterId", id);
        result.put("eventId", eventId);
        result.put("delivered", delivered);
        result.put("status", delivered ? "SENT" : ("SKIPPED".equals(eventStatus) ? "SKIPPED" : "RETRYING"));
        return result;
    }

    /** 运维控制台用的批量重投；逐条返回结果，单条失败不会中断整批。 */
    public Map<String, Object> redriveBatch(List<String> ids, Actor actor) {
        List<Map<String, Object>> results = new ArrayList<>();
        int delivered = 0;
        for (String id : ids == null ? List.<String>of() : ids) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("deadLetterId", id);
            try {
                Map<String, Object> r = redriveDeadLetter(id, actor);
                item.put("status", r.get("status"));
                item.put("delivered", r.get("delivered"));
                if (Boolean.TRUE.equals(r.get("delivered"))) {
                    delivered++;
                }
            } catch (Exception e) {
                item.put("status", "ERROR");
                item.put("error", e.getMessage());
            }
            results.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", results.size());
        out.put("delivered", delivered);
        out.put("results", results);
        return out;
    }

    /** O-04：不重投直接关闭死信（例如过期的索引快照或已知的坏事件）。 */
    public Map<String, Object> dismissDeadLetter(String id, String note, Actor actor) {
        Map<String, Object> dl = outboxRepo.findDeadLetter(id).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "死信不存在"));
        if (dl.get("resolved_at") != null) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "死信已处理");
        }
        String eventId = String.valueOf(dl.get("event_id"));
        String eventType = outboxRepo.findEvent(eventId).map(e -> str(e.get("event_type"))).orElse(null);
        String resolution = dismissalResolution(actor.userId(), note);
        outboxRepo.resolveDeadLetter(id, resolution);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("deadLetterId", id);
        detail.put("eventId", eventId);
        detail.put("eventType", eventType);
        detail.put("note", note == null || note.isBlank() ? null : note.trim());
        detail.put("resolution", resolution);
        audit.success(null, "DISMISS", detail);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deadLetterId", id);
        result.put("eventId", eventId);
        result.put("status", "DISMISSED");
        result.put("resolution", resolution);
        return result;
    }

    /** 运维控制台用的批量关闭；逐条返回结果，单条失败不会中断整批。 */
    public Map<String, Object> dismissBatch(List<String> ids, String note, Actor actor) {
        List<Map<String, Object>> results = new ArrayList<>();
        int dismissed = 0;
        for (String id : ids == null ? List.<String>of() : ids) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("deadLetterId", id);
            try {
                Map<String, Object> r = dismissDeadLetter(id, note, actor);
                item.put("status", r.get("status"));
                dismissed++;
            } catch (Exception e) {
                item.put("status", "ERROR");
                item.put("error", e.getMessage());
            }
            results.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", results.size());
        out.put("dismissed", dismissed);
        out.put("results", results);
        return out;
    }

    private static String dismissalResolution(String actorId, String note) {
        String base = "DISMISSED:" + actorId;
        if (note == null || note.isBlank()) {
            return base;
        }
        String full = base + ":" + note.trim().replaceAll("\\s+", " ");
        return full.length() <= 255 ? full : full.substring(0, 255);
    }

    public Map<String, Object> patrolDeadLetters() {
        long unresolved = outboxRepo.unresolvedDlqCount();
        int redriven = 0;
        int failed = 0;
        if (props.getOutbox().isPatrolAutoRedrive() && unresolved > 0) {
            Actor system = new Actor("system", java.util.Set.of());
            for (Map<String, Object> dl : outboxRepo.listUnresolvedDeadLetters(props.getOutbox().getPatrolRedriveLimit())) {
                try {
                    Map<String, Object> r = redriveDeadLetter(String.valueOf(dl.get("id")), system);
                    if (Boolean.TRUE.equals(r.get("delivered"))) {
                        redriven++;
                    } else {
                        failed++;
                    }
                } catch (Exception e) {
                    failed++;
                }
            }
        }
        // 只有未解决状态有变化或尝试过重投时才记巡检行，
        // 避免空闲的调度器把巡检表越写越大。
        Integer lastCount = outboxRepo.latestPatrolUnresolvedCount().orElse(null);
        boolean changed = lastCount == null || lastCount != unresolved;
        if (changed || redriven > 0 || failed > 0) {
            outboxRepo.insertPatrol((int) unresolved, redriven, failed > 0 ? "auto-redrive failures=" + failed : "scheduled dead-letter patrol");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runAt", Instant.now());
        out.put("unresolvedCount", unresolved);
        out.put("redrivenCount", redriven);
        out.put("failedRedriveCount", failed);
        return out;
    }

    public List<Map<String, Object>> listPatrols(int limit) {
        return outboxRepo.listPatrols(limit);
    }

    // ---------- 审计 ----------

    public PageResult<Map<String, Object>> searchAudit(String docId, String changeType, String operator, Instant from,
                                                       Instant to, String traceId, PageQuery page) {
        List<Map<String, Object>> items = ops.queryAudit(docId, changeType, operator, from, to, traceId, page.size(), page.offset());
        long total = ops.countAudit(docId, changeType, operator, from, to, traceId);
        return PageResult.of(items, page, total);
    }

    public List<Map<String, Object>> listDiffs(PageQuery page) {
        return ops.listDiffs(page.size(), page.offset());
    }

    public long countDiffs() {
        return ops.countDiffs();
    }

    public PageResult<Map<String, Object>> listReconcileHistory(PageQuery page) {
        return PageResult.of(ops.listReconcileRuns(page.size(), page.offset()), page, ops.countReconcileRuns());
    }

    public List<Map<String, Object>> listDiffsByRun(String runId) {
        return ops.listDiffsByRun(runId);
    }

    /** O-06：在对应快照上修复单条对账差异，修复验证通过后才标为 REPAIRED。 */
    /** 不尝试修复，直接关闭过期的 OPEN 对账差异（例如快照已清理或已知过期记录）。 */
    public Map<String, Object> ignoreDiff(String diffId, String note, Actor actor) {
        Map<String, Object> diff = ops.findDiff(diffId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "对账差异不存在"));
        String status = str(diff.get("status"));
        if ("IGNORED".equals(status)) {
            Map<String, Object> already = new LinkedHashMap<>();
            already.put("diffId", diffId);
            already.put("ignored", true);
            already.put("alreadyIgnored", true);
            already.put("status", "IGNORED");
            return already;
        }
        if (!"OPEN".equals(status)) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "仅待修复差异可忽略");
        }
        ops.markDiffIgnored(diffId);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("diffId", diffId);
        detail.put("storeType", diff.get("store_type"));
        detail.put("snapshotId", diff.get("snapshot_id"));
        detail.put("documentId", diff.get("document_id"));
        detail.put("note", note == null || note.isBlank() ? null : note.trim());
        audit.success(str(diff.get("document_id")), "IGNORE_DIFF", detail);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("diffId", diffId);
        out.put("ignored", true);
        out.put("status", "IGNORED");
        out.put("storeType", diff.get("store_type"));
        out.put("snapshotId", diff.get("snapshot_id"));
        return out;
    }

    public Map<String, Object> ignoreDiffBatch(List<String> ids, String note, Actor actor) {
        List<Map<String, Object>> results = new ArrayList<>();
        int ignored = 0;
        for (String id : ids == null ? List.<String>of() : ids) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("diffId", id);
            try {
                Map<String, Object> r = ignoreDiff(id, note, actor);
                item.put("status", r.get("status"));
                if (Boolean.TRUE.equals(r.get("ignored"))) {
                    ignored++;
                }
            } catch (Exception e) {
                item.put("status", "ERROR");
                item.put("error", e.getMessage());
            }
            results.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", results.size());
        out.put("ignored", ignored);
        out.put("results", results);
        return out;
    }

    public Map<String, Object> repairDiff(String diffId, Actor actor) {
        Map<String, Object> diff = ops.findDiff(diffId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "对账差异不存在"));
        if ("REPAIRED".equals(diff.get("status"))) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("diffId", diffId);
            out.put("repaired", true);
            out.put("alreadyRepaired", true);
            return out;
        }
        String docId = str(diff.get("document_id"));
        String kbId = null;
        if (docId != null) {
            DocumentRecord doc = catalog.findDocument(docId, true).orElse(null);
            if (doc != null) {
                kbId = doc.kbId();
            }
        }
        if (kbId == null && diff.get("run_id") != null) {
            kbId = ops.findReconcileRun(str(diff.get("run_id"))).map(m -> str(m.get("kb_id"))).orElse(null);
        }
        if (kbId == null) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "无法定位差异所属知识空间");
        }
        if (!Authz.isAdmin(actor)) {
            aclService.requireWriteKb(kbId, actor);
        }
        String storeType = diff.get("store_type") == null ? "VECTOR" : String.valueOf(diff.get("store_type")).toUpperCase();
        String snapshotId = str(diff.get("snapshot_id"));
        if (snapshotId == null && "GRAPH".equals(storeType)) {
            String detail = str(diff.get("detail"));
            if (detail != null && detail.startsWith("relation ")) {
                String relId = detail.substring("relation ".length()).split(" ")[0];
                RelationRecord rel = graphRepo.findRelation(relId).orElse(null);
                if (rel != null) {
                    snapshotId = rel.snapshotId();
                }
            }
        }
        if (snapshotId == null) {
            final String kbKey = kbId;
            Optional<Snapshot> active = release.currentActive(kbKey).flatMap(d -> builds.findSnapshot(d.snapshotId()));
            snapshotId = active.map(Snapshot::id).orElseGet(() -> builds.latestSnapshot(kbKey).map(Snapshot::id).orElse(null));
        }
        if (snapshotId == null) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "找不到可修复的快照");
        }
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "快照不存在"));
        if ("PURGED".equals(snapshot.status())) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "已清理的快照不可修复");
        }
        String eventType = "GRAPH".equals(storeType) ? "GRAPH_REBUILD" : "RECONCILE_REPAIR";
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kbId", kbId);
        payload.put("snapshotId", snapshotId);
        if (docId != null) {
            payload.put("docId", docId);
        }
        if (diff.get("revision_id") != null) {
            payload.put("revisionId", str(diff.get("revision_id")));
        }
        String eventId = outboxService.enqueue(kbId + "|" + snapshotId, eventType, payload);
        boolean delivered = dispatcher.dispatchEvent(eventId);
        boolean verified = delivered && reconciler.verifyRepair(diff, snapshotId);
        if (verified) {
            ops.markDiffRepaired(diffId);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("diffId", diffId);
        detail.put("storeType", storeType);
        detail.put("kbId", kbId);
        detail.put("snapshotId", snapshotId);
        detail.put("delivered", delivered);
        detail.put("verified", verified);
        if (verified) {
            audit.success(docId, "RECONCILE_REPAIR", detail);
        } else {
            audit.failure(docId, "RECONCILE_REPAIR", "repair verification failed", detail);
        }
        Map<String, Object> out = new LinkedHashMap<>(detail);
        out.put("repaired", verified);
        out.put("eventId", eventId);
        return out;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
