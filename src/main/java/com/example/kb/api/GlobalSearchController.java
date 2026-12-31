package com.example.kb.api;

import com.example.kb.common.Actor;
import com.example.kb.common.ApiResponse;
import com.example.kb.common.TraceContext;
import com.example.kb.service.GlobalSearchService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 跨知识库全局搜索（按标题搜文档 + 按内容搜有效分块）。 */
@RestController
@RequestMapping("/api")
public class GlobalSearchController {

    private final GlobalSearchService globalSearchService;

    public GlobalSearchController(GlobalSearchService globalSearchService) {
        this.globalSearchService = globalSearchService;
    }

    @GetMapping("/search/global")
    public ApiResponse<Map<String, Object>> search(@RequestParam String q,
                                                   @RequestParam(required = false) Integer limit) {
        Actor actor = TraceContext.requireActor();
        return ApiResponse.ok(globalSearchService.search(q, actor, limit == null ? 8 : limit));
    }
}
