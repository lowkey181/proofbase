package com.example.kb.api;

import com.example.kb.common.ApiResponse;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.common.PageQuery;
import com.example.kb.common.PageResult;
import com.example.kb.common.Actor;
import com.example.kb.common.TraceContext;
import com.example.kb.security.AclService;
import com.example.kb.security.Authz;
import com.example.kb.domain.ReviewTaskRecord;
import com.example.kb.index.consistency.IndexHealthService;
import com.example.kb.index.consistency.Reconciler;
import com.example.kb.observability.AlertRuleExporter;
import com.example.kb.observability.OpsService;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class OpsController {

    private final OpsService opsService;
    private final Reconciler reconciler;
    private final IndexHealthService indexHealthService;
    private final AlertRuleExporter alertRuleExporter;
    private final AclService aclService;

    public OpsController(OpsService opsService, Reconciler reconciler, IndexHealthService indexHealthService,
                         AlertRuleExporter alertRuleExporter, AclService aclService) {
        this.opsService = opsService;
        this.reconciler = reconciler;
        this.indexHealthService = indexHealthService;
        this.alertRuleExporter = alertRuleExporter;
        this.aclService = aclService;
    }

    private Actor actor() {
        return TraceContext.requireActor();
    }

    private void requireOpsRead() {
        Authz.require(actor(), "ops:read");
    }

    private void requireOpsWrite() {
        Authz.require(actor(), "ops:write");
    }

    private void requireOpsAdmin(String kbId) {
        Actor a = actor();
        if (kbId == null || kbId.isBlank()) {
            Authz.requireAdmin(a);
            return;
        }
        if (!Authz.isAdmin(a)) {
            aclService.requireAdminKb(kbId, a);
        }
    }

    public record ReviewResolveRequest(String decision, String comment, String relationType,
                                       Boolean reverseDirection, Double confidence) {
    }

    public record RedriveBatchRequest(List<String> ids) {
    }

    public record DismissRequest(String note) {
    }

    public record DismissBatchRequest(List<String> ids, String note) {
    }

    public record IgnoreDiffRequest(String note) {
    }

    public record IgnoreDiffBatchRequest(List<String> ids, String note) {
    }

    @PostMapping("/reconcile")
    public ResponseEntity<ApiResponse<Map<String, Object>>> reconcile(@RequestBody(required = false) Map<String, Object> body) {
        requireOpsWrite();
        String kbId = body == null || body.get("kbId") == null ? null : String.valueOf(body.get("kbId"));
        requireOpsAdmin(kbId);
        String runId = reconciler.start(kbId, true);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.ok(Map.of("runId", runId, "status", "RUNNING")));
    }

    @GetMapping("/reconcile/diffs")
    public ApiResponse<PageResult<Map<String, Object>>> diffs(@RequestParam(required = false) Integer page,
                                                              @RequestParam(required = false) Integer size) {
        requireOpsRead();
        PageQuery pq = PageQuery.of(page, size);
        return ApiResponse.ok(PageResult.of(opsService.listDiffs(pq), pq, opsService.countDiffs()));
    }

    @GetMapping("/reconcile/history")
    public ApiResponse<PageResult<Map<String, Object>>> reconcileHistory(@RequestParam(required = false) Integer page,
                                                                         @RequestParam(required = false) Integer size) {
        requireOpsRead();
        return ApiResponse.ok(opsService.listReconcileHistory(PageQuery.of(page, size)));
    }

    @PostMapping("/reconcile/diffs/{id}/repair")
    public ApiResponse<Map<String, Object>> repairDiff(@PathVariable String id) {
        requireOpsWrite();
        return ApiResponse.ok(opsService.repairDiff(id, actor()));
    }

    @PostMapping("/reconcile/diffs/{id}/ignore")
    public ApiResponse<Map<String, Object>> ignoreDiff(@PathVariable String id, @RequestBody(required = false) IgnoreDiffRequest req) {
        requireOpsWrite();
        return ApiResponse.ok(opsService.ignoreDiff(id, req == null ? null : req.note(), actor()));
    }

    @PostMapping("/reconcile/diffs/ignore-batch")
    public ApiResponse<Map<String, Object>> ignoreDiffBatch(@RequestBody IgnoreDiffBatchRequest req) {
        requireOpsWrite();
        return ApiResponse.ok(opsService.ignoreDiffBatch(req.ids(), req.note(), actor()));
    }

    @GetMapping("/reconcile/runs/{id}/diffs")
    public ApiResponse<List<Map<String, Object>>> reconcileRunDiffs(@PathVariable String id) {
        requireOpsRead();
        return ApiResponse.ok(opsService.listDiffsByRun(id));
    }

    @GetMapping("/dead-letters")
    public ApiResponse<PageResult<Map<String, Object>>> deadLetters(@RequestParam(required = false) Integer page,
                                                                    @RequestParam(required = false) Integer size) {
        requireOpsRead();
        return ApiResponse.ok(opsService.listDeadLetters(PageQuery.of(page, size)));
    }

    @PostMapping("/dead-letters/{id}/redrive")
    public ApiResponse<Map<String, Object>> redrive(@PathVariable String id) {
        requireOpsWrite();
        return ApiResponse.ok(opsService.redriveDeadLetter(id, actor()));
    }

    @PostMapping("/dead-letters/{id}/dismiss")
    public ApiResponse<Map<String, Object>> dismiss(@PathVariable String id, @RequestBody(required = false) DismissRequest req) {
        requireOpsWrite();
        return ApiResponse.ok(opsService.dismissDeadLetter(id, req == null ? null : req.note(), actor()));
    }

    @PostMapping("/dead-letters/dismiss-batch")
    public ApiResponse<Map<String, Object>> dismissBatch(@RequestBody DismissBatchRequest req) {
        requireOpsWrite();
        return ApiResponse.ok(opsService.dismissBatch(req.ids(), req.note(), actor()));
    }

    @GetMapping("/dead-letters/stats")
    public ApiResponse<Map<String, Object>> deadLetterStats() {
        requireOpsRead();
        return ApiResponse.ok(opsService.deadLetterStats());
    }

    @PostMapping("/dead-letters/redrive-batch")
    public ApiResponse<Map<String, Object>> redriveBatch(@RequestBody RedriveBatchRequest req) {
        requireOpsWrite();
        return ApiResponse.ok(opsService.redriveBatch(req.ids(), actor()));
    }

    @GetMapping("/dead-letters/patrols")
    public ApiResponse<List<Map<String, Object>>> patrols(@RequestParam(defaultValue = "20") int limit) {
        requireOpsRead();
        return ApiResponse.ok(opsService.listPatrols(Math.min(200, Math.max(1, limit))));
    }

    @PostMapping("/dead-letters/patrol")
    public ApiResponse<Map<String, Object>> patrol() {
        requireOpsWrite();
        return ApiResponse.ok(opsService.patrolDeadLetters());
    }

    @GetMapping("/review-tasks")
    public ApiResponse<PageResult<ReviewTaskRecord>> reviewTasks(@RequestParam(required = false) String status,
                                                                 @RequestParam(required = false) String type,
                                                                 @RequestParam(required = false) Integer page,
                                                                 @RequestParam(required = false) Integer size) {
        requireOpsRead();
        return ApiResponse.ok(opsService.listReviewTasks(status, type, PageQuery.of(page, size), actor()));
    }

    @PostMapping("/review-tasks/{id}")
    public ApiResponse<ReviewTaskRecord> resolveReview(@PathVariable String id, @RequestBody ReviewResolveRequest req) {
        requireOpsWrite();
        return ApiResponse.ok(opsService.resolveReview(id, req.decision(), req.comment(), actor(),
                req.relationType(), req.reverseDirection(), req.confidence()));
    }

    @GetMapping("/audit-logs")
    public ApiResponse<PageResult<Map<String, Object>>> auditLogs(@RequestParam(required = false) String docId,
                                                                  @RequestParam(required = false) String changeType,
                                                                  @RequestParam(required = false) String operator,
                                                                  @RequestParam(required = false) String from,
                                                                  @RequestParam(required = false) String to,
                                                                  @RequestParam(required = false) String traceId,
                                                                  @RequestParam(required = false) Integer page,
                                                                  @RequestParam(required = false) Integer size) {
        Authz.require(actor(), "audit:read");
        Instant fromInstant = parseInstant(from, "from");
        Instant toInstant = parseInstant(to, "to");
        return ApiResponse.ok(opsService.searchAudit(docId, changeType, operator, fromInstant, toInstant, traceId,
                PageQuery.of(page, size)));
    }

    @GetMapping("/index/health")
    public ApiResponse<Map<String, Object>> indexHealth() {
        requireOpsRead();
        return ApiResponse.ok(indexHealthService.health());
    }

    @PostMapping("/index/rebuild")
    public ResponseEntity<ApiResponse<Map<String, Object>>> indexRebuild(@RequestBody Map<String, Object> body) {
        requireOpsWrite();
        Actor actor = actor();
        String kbId = body.get("kbId") == null ? null : String.valueOf(body.get("kbId"));
        String documentId = body.get("documentId") == null ? null : String.valueOf(body.get("documentId"));
        String snapshotId = body.get("snapshotId") == null ? null : String.valueOf(body.get("snapshotId"));
        String store = body.get("store") == null ? null : String.valueOf(body.get("store"));
        if (kbId != null && !kbId.isBlank()) {
            if (!Authz.isAdmin(actor)) {
                aclService.requireWriteKb(kbId, actor);
            }
        } else if (!Authz.isAdmin(actor)) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN, "全局索引重建需要管理员权限");
        }
        Map<String, Object> data = indexHealthService.rebuildTargeted(kbId, snapshotId, store, documentId, actor);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.ok(data));
    }

    @GetMapping(value = "/observability/alerts/prometheus", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> prometheusRules() {
        requireOpsRead();
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/plain;charset=UTF-8"))
                .body(alertRuleExporter.prometheusRules());
    }

    private Instant parseInstant(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (Exception e) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, field + " 必须是 ISO-8601 时间");
        }
    }
}
