package com.example.kb.api;

import com.example.kb.common.ApiResponse;
import com.example.kb.common.TraceContext;
import com.example.kb.domain.EntityRecord;
import com.example.kb.graph.EntityService;
import com.example.kb.graph.GraphQualityService;
import com.example.kb.graph.GraphQueryService;
import com.example.kb.repository.GraphRepository;
import com.example.kb.security.AclService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/graph")
public class GraphController {

    private final GraphQueryService graphQuery;
    private final GraphQualityService graphQuality;
    private final EntityService entityService;
    private final GraphRepository graphRepo;
    private final AclService aclService;

    public GraphController(GraphQueryService graphQuery, GraphQualityService graphQuality, EntityService entityService,
                           GraphRepository graphRepo, AclService aclService) {
        this.graphQuery = graphQuery;
        this.graphQuality = graphQuality;
        this.entityService = entityService;
        this.graphRepo = graphRepo;
        this.aclService = aclService;
    }

    @GetMapping("/entities")
    public ApiResponse<List<EntityRecord>> entities(@RequestParam String kbId) {
        return ApiResponse.ok(graphQuery.listEntities(kbId, TraceContext.requireActor()));
    }

    @GetMapping("/entities/{id}/neighbors")
    public ApiResponse<Map<String, Object>> neighbors(@PathVariable String id, @RequestParam String kbId) {
        return ApiResponse.ok(graphQuery.neighbors(kbId, id, TraceContext.requireActor()));
    }

    @GetMapping("/entities/{id}/expand")
    public ApiResponse<Map<String, Object>> expand(@PathVariable String id, @RequestParam String kbId,
                                                   @RequestParam(defaultValue = "1") int hops) {
        return ApiResponse.ok(graphQuery.expand(kbId, id, hops, TraceContext.requireActor()));
    }

    @GetMapping("/path")
    public ApiResponse<Map<String, Object>> path(@RequestParam String kbId, @RequestParam("from") String from,
                                                 @RequestParam("to") String to) {
        return ApiResponse.ok(graphQuery.path(kbId, from, to, TraceContext.requireActor()));
    }

    @GetMapping("/overview")
    public ApiResponse<Map<String, Object>> overview(@RequestParam String kbId,
                                                     @RequestParam(required = false) Integer maxNodes,
                                                     @RequestParam(required = false) Integer maxEdges) {
        return ApiResponse.ok(graphQuery.overview(kbId, maxNodes, maxEdges, TraceContext.requireActor()));
    }

    @GetMapping("/relations")
    public ApiResponse<com.example.kb.common.PageResult<Map<String, Object>>> relations(
            @RequestParam String kbId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String reviewStatus,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(graphQuery.listRelations(kbId, com.example.kb.common.PageQuery.of(page, size),
                q, type, reviewStatus, TraceContext.requireActor()));
    }

    @GetMapping("/merges")
    public ApiResponse<List<Map<String, Object>>> merges(@RequestParam String kbId) {
        return ApiResponse.ok(graphQuery.listMerges(kbId, TraceContext.requireActor()));
    }

    @GetMapping("/relations/{id}")
    public ApiResponse<Map<String, Object>> relationDetail(@PathVariable String id) {
        return ApiResponse.ok(graphQuery.relationDetail(id, TraceContext.requireActor()));
    }

    @GetMapping("/quality")
    public ApiResponse<Map<String, Object>> quality(@RequestParam String kbId,
                                                    @RequestParam(required = false) Integer sampleSize) {
        return ApiResponse.ok(graphQuality.evaluate(kbId, sampleSize, TraceContext.requireActor()));
    }

    @GetMapping("/quality/samples")
    public ApiResponse<Map<String, Object>> qualitySamples(@RequestParam String kbId,
                                                           @RequestParam(required = false) Integer sampleSize) {
        return ApiResponse.ok(graphQuality.samples(kbId, sampleSize, TraceContext.requireActor()));
    }

    @PostMapping("/quality/annotations")
    public ApiResponse<Map<String, Object>> annotateQuality(@RequestParam String kbId,
                                                            @RequestBody Map<String, Object> body) {
        Object raw = body == null ? null : body.get("annotations");
        List<Map<String, Object>> list = new ArrayList<>();
        if (raw instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> e : m.entrySet()) {
                        item.put(String.valueOf(e.getKey()), e.getValue());
                    }
                    list.add(item);
                }
            }
        }
        return ApiResponse.ok(graphQuality.annotate(kbId, list, TraceContext.requireActor()));
    }

    @PostMapping("/merges/{id}/rollback")
    public ApiResponse<Map<String, Object>> rollbackMerge(@PathVariable String id) {
        com.example.kb.common.Actor actor = TraceContext.requireActor();
        Map<String, Object> merge = graphRepo.findMerge(id)
                .orElseThrow(() -> new com.example.kb.common.KbException(com.example.kb.common.ErrorCode.RESOURCE_NOT_FOUND, "合并记录不存在"));
        aclService.requireWriteKb(String.valueOf(merge.get("kb_id")), actor);
        return ApiResponse.ok(entityService.rollbackMerge(id, actor.userId()));
    }
}
