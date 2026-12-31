package com.example.kb.api;

import com.example.kb.common.ApiResponse;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.common.TraceContext;
import com.example.kb.observability.StructuredQueryService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * D-15 / H-13：结构化查询接口。请求体只能包含结构化字段，任何原始 SQL 字段
 * 或未知 key 都会在进入查询构建器之前被拒绝。
 */
@RestController
@RequestMapping("/api")
public class StructuredQueryController {

    private static final Set<String> ALLOWED_KEYS = Set.of("kbId", "tableId", "metrics", "dimensions", "filters", "limit");

    private final StructuredQueryService service;

    public StructuredQueryController(StructuredQueryService service) {
        this.service = service;
    }

    @GetMapping("/structured-query/tables")
    public ApiResponse<List<Map<String, Object>>> tables(@org.springframework.web.bind.annotation.RequestParam String kbId) {
        return ApiResponse.ok(service.listTables(kbId, TraceContext.requireActor()));
    }

    @PostMapping("/structured-query")
    @SuppressWarnings("unchecked")
    public ApiResponse<Map<String, Object>> query(@RequestBody Map<String, Object> body) {
        for (String key : body.keySet()) {
            if (!ALLOWED_KEYS.contains(key)) {
                throw new KbException(ErrorCode.VALIDATION_FAILED, "不接受的字段（禁止原始 SQL 或越权参数）: " + key);
            }
        }
        String kbId = body.get("kbId") == null ? null : String.valueOf(body.get("kbId"));
        if (kbId == null || kbId.isBlank()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "kbId 不能为空");
        }
        String tableId = body.get("tableId") == null ? null : String.valueOf(body.get("tableId"));
        List<StructuredQueryService.MetricSpec> metrics = new ArrayList<>();
        if (body.get("metrics") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    Map<String, Object> mm = (Map<String, Object>) m;
                    metrics.add(new StructuredQueryService.MetricSpec(str(mm.get("fn")), str(mm.get("column")), str(mm.get("alias"))));
                }
            }
        }
        List<String> dimensions = new ArrayList<>();
        if (body.get("dimensions") instanceof List<?> list) {
            for (Object o : list) {
                dimensions.add(String.valueOf(o));
            }
        }
        List<StructuredQueryService.FilterSpec> filters = new ArrayList<>();
        if (body.get("filters") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    Map<String, Object> mm = (Map<String, Object>) m;
                    filters.add(new StructuredQueryService.FilterSpec(str(mm.get("column")), str(mm.get("op")), mm.get("value")));
                }
            }
        }
        Integer limit = body.get("limit") instanceof Number n ? n.intValue() : null;
        return ApiResponse.ok(service.execute(kbId, tableId, metrics, dimensions, filters, limit, TraceContext.requireActor()));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
