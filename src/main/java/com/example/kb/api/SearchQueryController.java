package com.example.kb.api;

import com.example.kb.common.ApiResponse;
import com.example.kb.common.TraceContext;
import com.example.kb.generation.ConversationService;
import com.example.kb.generation.FeedbackService;
import com.example.kb.generation.GenerationService;
import com.example.kb.retrieval.RetrievalService;
import com.example.kb.retrieval.SearchOutcome;
import com.example.kb.retrieval.TraceService;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api")
public class SearchQueryController {

    private final RetrievalService retrievalService;
    private final GenerationService generationService;
    private final TraceService traceService;
    private final ConversationService conversationService;
    private final FeedbackService feedbackService;

    public SearchQueryController(RetrievalService retrievalService, GenerationService generationService,
                                 TraceService traceService, ConversationService conversationService,
                                 FeedbackService feedbackService) {
        this.retrievalService = retrievalService;
        this.generationService = generationService;
        this.traceService = traceService;
        this.conversationService = conversationService;
        this.feedbackService = feedbackService;
    }

    public record SearchRequest(String kbId, String query, Map<String, Object> filters, Integer topK) {
    }

    public record QueryRequest(String kbId, String query, String sessionId, Integer topK, Map<String, Object> filters) {
    }

    public record FeedbackRequest(String traceId, String rating, String comment) {
    }

    @PostMapping("/search")
    public ApiResponse<SearchOutcome> search(@RequestBody SearchRequest req) {
        return ApiResponse.ok(retrievalService.search(req.kbId(), req.query(), req.filters(), req.topK(),
                TraceContext.requireActor()));
    }

    @PostMapping("/query")
    public ApiResponse<GenerationService.QueryResponse> query(@RequestBody QueryRequest req) {
        return ApiResponse.ok(generationService.answer(req.kbId(), req.query(), req.sessionId(), req.topK(), req.filters(),
                TraceContext.requireActor()));
    }

    @PostMapping(value = "/query/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestBody QueryRequest req) {
        return generationService.stream(req.kbId(), req.query(), req.sessionId(), req.topK(), req.filters(),
                TraceContext.requireActor());
    }

    @GetMapping("/traces/{traceId}")
    public ApiResponse<Map<String, Object>> trace(@PathVariable String traceId) {
        return ApiResponse.ok(traceService.replay(traceId, TraceContext.requireActor()));
    }

    @GetMapping("/traces/{traceId}/context")
    public ApiResponse<Map<String, Object>> context(@PathVariable String traceId) {
        return ApiResponse.ok(traceService.context(traceId, TraceContext.requireActor()));
    }

    @GetMapping("/traces/{traceId}/prompt")
    public ApiResponse<Map<String, Object>> prompt(@PathVariable String traceId) {
        return ApiResponse.ok(traceService.prompt(traceId, TraceContext.requireActor()));
    }

    @PostMapping("/feedback")
    public ApiResponse<Map<String, Object>> feedback(@RequestBody FeedbackRequest req) {
        return ApiResponse.ok(feedbackService.submit(req.traceId(), req.rating(), req.comment(), TraceContext.requireActor()));
    }

    @GetMapping("/conversations")
    public ApiResponse<com.example.kb.common.PageResult<Map<String, Object>>> conversations(
            @org.springframework.web.bind.annotation.RequestParam(required = false) String kbId,
            @org.springframework.web.bind.annotation.RequestParam(required = false) Integer page,
            @org.springframework.web.bind.annotation.RequestParam(required = false) Integer size) {
        return ApiResponse.ok(conversationService.list(kbId, TraceContext.requireActor(),
                com.example.kb.common.PageQuery.of(page, size)));
    }

    @GetMapping("/conversations/{id}")
    public ApiResponse<Map<String, Object>> conversation(@PathVariable String id) {
        return ApiResponse.ok(conversationService.getConversation(id, TraceContext.requireActor()));
    }

    @org.springframework.web.bind.annotation.PatchMapping("/conversations/{id}")
    public ApiResponse<Map<String, Object>> renameConversation(@PathVariable String id,
                                                               @RequestBody Map<String, Object> body) {
        String title = body == null || body.get("title") == null ? null : String.valueOf(body.get("title"));
        return ApiResponse.ok(conversationService.rename(id, title, TraceContext.requireActor()));
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/conversations/{id}")
    public ApiResponse<Map<String, Object>> deleteConversation(@PathVariable String id) {
        return ApiResponse.ok(conversationService.delete(id, TraceContext.requireActor()));
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/conversations/{id}/messages/last")
    public ApiResponse<Map<String, Object>> deleteLastTurn(@PathVariable String id) {
        return ApiResponse.ok(conversationService.deleteLastTurn(id, TraceContext.requireActor()));
    }
}
