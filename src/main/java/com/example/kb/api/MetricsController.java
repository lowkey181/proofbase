package com.example.kb.api;

import com.example.kb.common.Actor;
import com.example.kb.common.ApiResponse;
import com.example.kb.common.TraceContext;
import com.example.kb.observability.MetricsQueryService;
import com.example.kb.security.AclService;
import com.example.kb.security.Authz;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/metrics")
public class MetricsController {

    private final MetricsQueryService metricsQueryService;
    private final AclService aclService;

    public MetricsController(MetricsQueryService metricsQueryService, AclService aclService) {
        this.metricsQueryService = metricsQueryService;
        this.aclService = aclService;
    }

    @GetMapping("/summary")
    public ApiResponse<Map<String, Object>> summary(@RequestParam(required = false) String kbId) {
        Actor actor = TraceContext.requireActor();
        Authz.require(actor, "ops:read");
        if (kbId != null && !kbId.isBlank()) {
            aclService.requireReadKb(kbId, actor);
        }
        return ApiResponse.ok(metricsQueryService.summary(kbId));
    }

    @GetMapping("/timeseries")
    public ApiResponse<Map<String, Object>> timeseries(@RequestParam(required = false) String metric,
                                                       @RequestParam(required = false) String kbId,
                                                       @RequestParam(required = false) Integer minutes,
                                                       @RequestParam(required = false) Integer bucketSeconds) {
        Actor actor = TraceContext.requireActor();
        Authz.require(actor, "ops:read");
        if (kbId != null && !kbId.isBlank()) {
            aclService.requireReadKb(kbId, actor);
        }
        return ApiResponse.ok(metricsQueryService.timeseries(metric, kbId, minutes, bucketSeconds));
    }
}
