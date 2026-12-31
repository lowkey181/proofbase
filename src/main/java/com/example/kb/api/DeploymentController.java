package com.example.kb.api;

import com.example.kb.common.ApiResponse;
import com.example.kb.common.TraceContext;
import com.example.kb.domain.Deployment;
import com.example.kb.release.DeploymentService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/deployments")
public class DeploymentController {

    private final DeploymentService deploymentService;
    private final com.example.kb.config.KbProperties props;

    public DeploymentController(DeploymentService deploymentService, com.example.kb.config.KbProperties props) {
        this.deploymentService = deploymentService;
        this.props = props;
    }

    @GetMapping("/gray-thresholds")
    public ApiResponse<Map<String, Object>> grayThresholds() {
        com.example.kb.config.KbProperties.Deploy deploy = props.getDeploy();
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("windowSeconds", deploy.getGrayEvaluateWindow().toSeconds());
        out.put("minHitRate", deploy.getGrayMinHitRate());
        out.put("maxAvgLatencyMs", deploy.getGrayMaxAvgLatencyMs());
        out.put("minCitationAccuracy", deploy.getGrayMinCitationAccuracy());
        out.put("maxNegativeFeedbackRate", deploy.getGrayMaxNegativeFeedbackRate());
        return ApiResponse.ok(out);
    }

    public record PublishRequest(String kbId, String snapshotId, Integer grayRatio, Boolean dualRun) {
    }

    public record RollbackRequest(String targetSnapshotId) {
    }

    public record GrayRequest(Integer grayRatio, Boolean dualRun) {
    }

    @PostMapping
    public ApiResponse<Deployment> publish(@RequestBody PublishRequest req) {
        return ApiResponse.ok(deploymentService.publish(req.kbId(), req.snapshotId(), req.grayRatio(), req.dualRun(),
                TraceContext.requireActor()));
    }

    @PostMapping("/{id}/rollback")
    public ApiResponse<Deployment> rollback(@PathVariable String id, @RequestBody(required = false) RollbackRequest req) {
        return ApiResponse.ok(deploymentService.rollback(id, req == null ? null : req.targetSnapshotId(),
                TraceContext.requireActor()));
    }

    @PutMapping("/{id}/gray")
    public ApiResponse<Deployment> gray(@PathVariable String id, @RequestBody GrayRequest req) {
        return ApiResponse.ok(deploymentService.setGray(id, req.grayRatio(), req.dualRun(), TraceContext.requireActor()));
    }

    @PostMapping("/{id}/pause")
    public ApiResponse<Deployment> pause(@PathVariable String id) {
        return ApiResponse.ok(deploymentService.pause(id, TraceContext.requireActor()));
    }

    @PostMapping("/{id}/resume")
    public ApiResponse<Deployment> resume(@PathVariable String id) {
        return ApiResponse.ok(deploymentService.resume(id, TraceContext.requireActor()));
    }

    @PostMapping("/{id}/promote")
    public ApiResponse<Deployment> promote(@PathVariable String id) {
        return ApiResponse.ok(deploymentService.promote(id, TraceContext.requireActor()));
    }

    @GetMapping("/dual-run-coverage")
    public ApiResponse<Map<String, Object>> dualRunCoverage(@RequestParam String kbId) {
        return ApiResponse.ok(deploymentService.dualRunCoverage(kbId, TraceContext.requireActor()));
    }
}
