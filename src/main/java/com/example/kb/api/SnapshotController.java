package com.example.kb.api;

import com.example.kb.common.ApiResponse;
import com.example.kb.common.PageQuery;
import com.example.kb.common.PageResult;
import com.example.kb.common.TraceContext;
import com.example.kb.release.SnapshotService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class SnapshotController {

    private final SnapshotService snapshotService;

    public SnapshotController(SnapshotService snapshotService) {
        this.snapshotService = snapshotService;
    }

    @GetMapping("/kbs/{kbId}/snapshots")
    public ApiResponse<PageResult<Map<String, Object>>> list(@PathVariable String kbId,
                                                             @RequestParam(required = false) Integer page,
                                                             @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(snapshotService.listByKb(kbId, TraceContext.requireActor(), PageQuery.of(page, size)));
    }

    @GetMapping("/snapshots/{id}/eval")
    public ApiResponse<Map<String, Object>> eval(@PathVariable String id) {
        return ApiResponse.ok(snapshotService.evalResult(id, TraceContext.requireActor()));
    }

    @PostMapping("/snapshots/{id}/purge")
    public ApiResponse<Map<String, Object>> purge(@PathVariable String id) {
        return ApiResponse.ok(snapshotService.purge(id, TraceContext.requireActor()));
    }
}
