package com.example.kb.api;

import com.example.kb.build.BuildService;
import com.example.kb.common.Actor;
import com.example.kb.common.ApiResponse;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.common.TraceContext;
import com.example.kb.domain.BuildTask;
import com.example.kb.security.AclService;
import com.example.kb.security.Authz;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/builds")
public class BuildController {

    private final BuildService buildService;
    private final AclService aclService;

    public BuildController(BuildService buildService, AclService aclService) {
        this.buildService = buildService;
        this.aclService = aclService;
    }

    public record StartBuildRequest(String kbId, String mode) {
    }

    @PostMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> start(@RequestBody StartBuildRequest req) {
        String taskId = buildService.startBuild(req.kbId(), req.mode() == null ? "INCREMENTAL" : req.mode(),
                TraceContext.requireActor());
        BuildTask task = buildService.getTask(taskId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("buildTaskId", taskId);
        data.put("snapshotId", task.snapshotId());
        data.put("status", task.status());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.ok(data));
    }

    @GetMapping
    public ApiResponse<com.example.kb.common.PageResult<BuildTask>> list(@RequestParam(required = false) String kbId,
                                                                          @RequestParam(required = false) String status,
                                                                          @RequestParam(required = false) Integer page,
                                                                          @RequestParam(required = false) Integer size) {
        Actor actor = TraceContext.requireActor();
        if (kbId == null || kbId.isBlank()) {
            Authz.requireAdmin(actor);
        } else {
            aclService.requireReadKb(kbId, actor);
        }
        com.example.kb.common.PageQuery pq = com.example.kb.common.PageQuery.of(page, size);
        return ApiResponse.ok(buildService.listTasks(kbId, status, pq));
    }

    @GetMapping("/{id}")
    public ApiResponse<BuildTask> get(@PathVariable String id) {
        BuildTask task = buildService.getTask(id);
        aclService.requireReadKb(task.kbId(), TraceContext.requireActor());
        return ApiResponse.ok(task);
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<BuildTask> cancel(@PathVariable String id) {
        return ApiResponse.ok(buildService.cancel(id, TraceContext.requireActor()));
    }

    @PostMapping("/{id}/stages/{stage}/rerun")
    public ResponseEntity<ApiResponse<Map<String, Object>>> rerun(@PathVariable String id, @PathVariable String stage) {
        String taskId = buildService.rerunStage(id, stage, TraceContext.requireActor());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.ok(Map.of("buildTaskId", taskId)));
    }

    @PostMapping("/{id}/resume")
    public ResponseEntity<ApiResponse<Map<String, Object>>> resume(@PathVariable String id) {
        BuildTask task = buildService.resume(id, TraceContext.requireActor());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.ok(Map.of("buildTaskId", id, "status", task.status())));
    }
}
