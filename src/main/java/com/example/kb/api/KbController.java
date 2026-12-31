package com.example.kb.api;

import com.example.kb.common.Actor;
import com.example.kb.common.ApiResponse;
import com.example.kb.common.PageQuery;
import com.example.kb.common.PageResult;
import com.example.kb.common.TraceContext;
import com.example.kb.domain.AclEntry;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.Kb;
import com.example.kb.service.DocumentService;
import com.example.kb.service.KbService;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/kbs")
public class KbController {

    private final KbService kbService;
    private final DocumentService documentService;
    private final com.example.kb.release.DeploymentService deploymentService;

    public KbController(KbService kbService, DocumentService documentService,
                        com.example.kb.release.DeploymentService deploymentService) {
        this.kbService = kbService;
        this.documentService = documentService;
        this.deploymentService = deploymentService;
    }

    public record CreateKbRequest(String name, String description, String defaultStrategy, Map<String, Object> chunkConfig) {
    }

    public record UpdateKbRequest(String name, String description, String defaultStrategy, Map<String, Object> chunkConfig) {
    }

    public record AclRequest(java.util.List<AclEntry> acl) {
    }

    @PostMapping
    public ApiResponse<Kb> create(@RequestBody CreateKbRequest req) {
        Actor actor = TraceContext.requireActor();
        return ApiResponse.ok(kbService.create(req.name(), req.description(), req.defaultStrategy(), req.chunkConfig(), actor));
    }

    @GetMapping
    public ApiResponse<PageResult<Kb>> list(@RequestParam(required = false) String q,
                                            @RequestParam(required = false) Integer page,
                                            @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(kbService.list(TraceContext.requireActor(), PageQuery.of(page, size), q));
    }

    @GetMapping("/deleted")
    public ApiResponse<java.util.List<Map<String, Object>>> deleted() {
        return ApiResponse.ok(kbService.listDeleted(TraceContext.requireActor()));
    }

    @PostMapping("/{id}/restore")
    public ApiResponse<Map<String, Object>> restore(@PathVariable String id) {
        return ApiResponse.ok(kbService.restore(id, TraceContext.requireActor()));
    }

    @GetMapping("/document-counts")
    public ApiResponse<Map<String, Long>> documentCounts() {
        return ApiResponse.ok(kbService.documentCounts(TraceContext.requireActor()));
    }

    @GetMapping("/{id}")
    public ApiResponse<Kb> get(@PathVariable String id) {
        return ApiResponse.ok(kbService.get(id, TraceContext.requireActor()));
    }

    @PutMapping("/{id}")
    public ApiResponse<Kb> update(@PathVariable String id, @RequestBody UpdateKbRequest req) {
        return ApiResponse.ok(kbService.update(id, req.name(), req.description(), req.defaultStrategy(), req.chunkConfig(), TraceContext.requireActor()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Map<String, Object>> delete(@PathVariable String id,
                                                   @RequestParam(defaultValue = "false") boolean cascade,
                                                   @RequestParam(required = false) String reason) {
        return ApiResponse.ok(kbService.delete(id, cascade, reason, TraceContext.requireActor()));
    }

    @PutMapping("/{id}/acl")
    public ApiResponse<Kb> setAcl(@PathVariable String id, @RequestBody AclRequest req) {
        return ApiResponse.ok(kbService.setAcl(id, req.acl(), TraceContext.requireActor()));
    }

    @GetMapping("/{id}/members")
    public ApiResponse<java.util.List<Map<String, Object>>> members(@PathVariable String id) {
        return ApiResponse.ok(kbService.listMembers(id, TraceContext.requireActor()));
    }

    public record MemberRequest(String principalType, String principalId, String permission) {
    }

    @PostMapping("/{id}/members")
    public ApiResponse<java.util.List<Map<String, Object>>> addMember(@PathVariable String id,
                                                                      @RequestBody MemberRequest req) {
        return ApiResponse.ok(kbService.addMember(id, req.principalType(), req.principalId(), req.permission(),
                TraceContext.requireActor()));
    }

    @DeleteMapping("/{id}/members/{principalType}/{principalId}")
    public ApiResponse<java.util.List<Map<String, Object>>> removeMember(@PathVariable String id,
                                                                         @PathVariable String principalType,
                                                                         @PathVariable String principalId) {
        return ApiResponse.ok(kbService.removeMember(id, principalType, principalId, TraceContext.requireActor()));
    }

    @GetMapping("/{id}/documents")
    public ApiResponse<PageResult<DocumentRecord>> documents(@PathVariable String id,
                                                             @RequestParam(required = false) String q,
                                                             @RequestParam(required = false) String tag,
                                                             @RequestParam(required = false) String status,
                                                             @RequestParam(required = false) String sort,
                                                             @RequestParam(required = false) String order,
                                                             @RequestParam(required = false) Integer page,
                                                             @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(documentService.listByKb(id, TraceContext.requireActor(), PageQuery.of(page, size),
                q, tag, status, sort, order));
    }

    @GetMapping("/{id}/documents/summaries")
    public ApiResponse<PageResult<Map<String, Object>>> documentSummaries(@PathVariable String id,
                                                                         @RequestParam(required = false) String q,
                                                                         @RequestParam(required = false) String tag,
                                                                         @RequestParam(required = false) String status,
                                                                         @RequestParam(required = false) String sort,
                                                                         @RequestParam(required = false) String order,
                                                                         @RequestParam(required = false) Integer page,
                                                                         @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(documentService.listSummaries(id, TraceContext.requireActor(), PageQuery.of(page, size),
                q, tag, status, sort, order));
    }

    @GetMapping("/{id}/deployments")
    public ApiResponse<PageResult<Map<String, Object>>> deployments(@PathVariable String id,
                                                                    @RequestParam(required = false) Integer page,
                                                                    @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(deploymentService.list(id, TraceContext.requireActor(), PageQuery.of(page, size)));
    }
}
