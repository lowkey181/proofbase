package com.example.kb.api;

import com.example.kb.common.ApiResponse;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.common.TraceContext;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.QueryRepository;
import com.example.kb.security.AclService;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/chunks")
public class ChunkController {

    private final ContentRepository content;
    private final CatalogRepository catalog;
    private final QueryRepository queryRepo;
    private final AclService aclService;

    public ChunkController(ContentRepository content, CatalogRepository catalog, QueryRepository queryRepo,
                           AclService aclService) {
        this.content = content;
        this.catalog = catalog;
        this.queryRepo = queryRepo;
        this.aclService = aclService;
    }

    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> get(@PathVariable String id) {
        Chunk chunk = requireChunk(id, TraceContext.requireActor());
        DocumentRecord doc = catalog.findDocument(chunk.documentId(), true).orElse(null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("chunk", chunk);
        out.put("document", doc == null ? null : Map.of("id", doc.id(), "title", doc.title(),
                "sourceName", doc.sourceName() == null ? "" : doc.sourceName(), "kbId", doc.kbId()));
        return ApiResponse.ok(out);
    }

    @GetMapping("/{id}/stats")
    public ApiResponse<Map<String, Object>> stats(@PathVariable String id) {
        Chunk chunk = requireChunk(id, TraceContext.requireActor());
        Map<String, Object> stats = queryRepo.chunkCitationStats(chunk.id());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("chunkId", chunk.id());
        out.put("documentId", chunk.documentId());
        out.put("kbId", chunk.kbId());
        Object count = stats.get("cited_count");
        out.put("citedCount", count instanceof Number n ? n.longValue() : 0L);
        out.put("lastCitedAt", stats.get("last_cited_at"));
        return ApiResponse.ok(out);
    }

    private Chunk requireChunk(String id, com.example.kb.common.Actor actor) {
        Chunk chunk = content.findChunk(id).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "切片不存在"));
        aclService.requireReadDocument(chunk.documentId(), actor);
        return chunk;
    }
}
