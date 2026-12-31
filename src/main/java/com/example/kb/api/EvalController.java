package com.example.kb.api;

import com.example.kb.common.ApiResponse;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.Json;
import com.example.kb.common.KbException;
import com.example.kb.common.PageQuery;
import com.example.kb.common.PageResult;
import com.example.kb.common.TraceContext;
import com.example.kb.domain.EvalQuestion;
import com.example.kb.evaluation.EvalAuthoringService;
import com.example.kb.evaluation.EvalService;
import com.example.kb.repository.EvalRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
@RequestMapping("/api/eval")
public class EvalController {

    private final EvalService evalService;
    private final EvalRepository evalRepo;
    private final EvalAuthoringService authoringService;

    public EvalController(EvalService evalService, EvalRepository evalRepo, EvalAuthoringService authoringService) {
        this.evalService = evalService;
        this.evalRepo = evalRepo;
        this.authoringService = authoringService;
    }

    public record RunRequest(String kbId, String snapshotId, String evalSetVersion, String baselineRunId) {
    }

    public record SuggestRequest(String kbId, String query, String docId, String keyword, String sectionPath, Integer topK) {
    }

    public record GenerateRequest(String kbId, List<EvalAuthoringService.SectionRef> sections, Integer countPerSection,
                                  String instructions) {
    }

    public record ReviewRequest(String questionId, String verdict, Boolean answerCorrect, Boolean citationCorrect, String comment) {
    }

    @PostMapping("/runs")
    public ResponseEntity<ApiResponse<Map<String, Object>>> startRun(@RequestBody RunRequest req) {
        String runId = evalService.startRun(req.kbId(), req.snapshotId(), req.evalSetVersion(), req.baselineRunId(),
                TraceContext.requireActor());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("runId", runId);
        data.put("status", "RUNNING");
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.ok(data));
    }

    @GetMapping("/runs")
    public ApiResponse<PageResult<Map<String, Object>>> runs(@RequestParam(required = false) String kbId,
                                                             @RequestParam(required = false) Integer page,
                                                             @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(evalService.listRuns(kbId, PageQuery.of(page, size), TraceContext.requireActor()));
    }

    @GetMapping("/runs/{id}")
    public ApiResponse<Map<String, Object>> getRun(@PathVariable String id) {
        return ApiResponse.ok(evalService.getRun(id, TraceContext.requireActor()));
    }

    @GetMapping("/runs/{id}/report")
    public ApiResponse<Map<String, Object>> report(@PathVariable String id) {
        Map<String, Object> report = evalService.buildReport(id, TraceContext.requireActor());
        Map<String, Object> out = new LinkedHashMap<>(report);
        out.put("markdown", com.example.kb.evaluation.EvalReportRenderer.markdown(report));
        return ApiResponse.ok(out);
    }

    @PostMapping("/runs/{id}/review")
    public ApiResponse<Map<String, Object>> review(@PathVariable String id, @RequestBody ReviewRequest req) {
        int updated = evalService.review(id, req.questionId(), req.verdict(), req.answerCorrect(), req.citationCorrect(),
                req.comment(), TraceContext.requireActor());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("updated", updated);
        out.put("questionId", req.questionId());
        out.put("verdict", req.verdict() == null ? null : req.verdict().toUpperCase());
        out.put("answerCorrect", req.answerCorrect());
        out.put("citationCorrect", req.citationCorrect());
        out.put("comment", req.comment());
        return ApiResponse.ok(out);
    }

    @GetMapping("/questions")
    public ApiResponse<PageResult<EvalQuestion>> questions(@RequestParam(required = false) String kbId,
                                                           @RequestParam(required = false) String version,
                                                           @RequestParam(required = false) Integer page,
                                                           @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(evalService.listQuestions(kbId, version, PageQuery.of(page, size), TraceContext.requireActor()));
    }

    @PostMapping("/questions/preview")
    public ApiResponse<Map<String, Object>> previewQuestion(@RequestBody Map<String, Object> body) {
        String kbId = body == null || body.get("kbId") == null ? (body == null || body.get("kb_id") == null ? null : String.valueOf(body.get("kb_id")))
                : String.valueOf(body.get("kbId"));
        return ApiResponse.ok(evalService.previewQuestion(kbId, parseQuestion(body == null ? Map.of() : body), TraceContext.requireActor()));
    }

    @PostMapping("/questions/preview-batch")
    @SuppressWarnings("unchecked")
    public ApiResponse<Map<String, Object>> previewQuestions(@RequestBody Map<String, Object> body) {
        String kbId = body == null || body.get("kbId") == null ? (body == null || body.get("kb_id") == null ? null : String.valueOf(body.get("kb_id")))
                : String.valueOf(body.get("kbId"));
        List<EvalQuestion> questions = new ArrayList<>();
        Object raw = body == null ? null : body.get("questions");
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    questions.add(parseQuestion((Map<String, Object>) m));
                } else {
                    questions.add(null);
                }
            }
        }
        return ApiResponse.ok(evalService.previewQuestions(kbId, questions, TraceContext.requireActor()));
    }

    @PostMapping("/questions/suggest-chunks")
    public ApiResponse<List<Map<String, Object>>> suggestChunks(@RequestBody SuggestRequest req) {
        return ApiResponse.ok(evalService.suggestChunks(req.kbId(), req.query(), req.docId(), req.keyword(),
                req.sectionPath(), req.topK(), TraceContext.requireActor()));
    }

    @GetMapping("/questions/outline")
    public ApiResponse<Map<String, Object>> outline(@RequestParam String kbId) {
        return ApiResponse.ok(evalService.outline(kbId, TraceContext.requireActor()));
    }

    @PostMapping("/questions/generate")
    public ApiResponse<Map<String, Object>> generateQuestions(@RequestBody GenerateRequest req) {
        return ApiResponse.ok(authoringService.generateDrafts(req.kbId(), req.sections(), req.countPerSection(),
                req.instructions(), TraceContext.requireActor()));
    }

    @PostMapping("/questions")
    @SuppressWarnings("unchecked")
    public ApiResponse<List<EvalQuestion>> addQuestions(@RequestBody Object body) {
        List<Map<String, Object>> rawList = new ArrayList<>();
        String version = null;
        String kbId = null;
        if (body instanceof List<?> list) {
            for (Object o : list) {
                rawList.add((Map<String, Object>) o);
            }
        } else if (body instanceof Map<?, ?> map) {
            if (map.get("questions") instanceof List<?> list) {
                version = map.get("version") == null ? null : String.valueOf(map.get("version"));
                kbId = map.get("kbId") == null ? (map.get("kb_id") == null ? null : String.valueOf(map.get("kb_id")))
                        : String.valueOf(map.get("kbId"));
                for (Object o : list) {
                    rawList.add((Map<String, Object>) o);
                }
            } else {
                rawList.add((Map<String, Object>) map);
            }
        }
        if (rawList.isEmpty()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "评测题内容不能为空");
        }
        List<EvalQuestion> questions = new ArrayList<>();
        for (Map<String, Object> m : rawList) {
            questions.add(parseQuestion(m));
        }
        return ApiResponse.ok(evalService.addQuestions(questions, version, kbId, TraceContext.requireActor()));
    }

    @org.springframework.web.bind.annotation.PutMapping("/questions/{id}")
    public ApiResponse<EvalQuestion> updateQuestion(@PathVariable String id, @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(evalService.updateQuestion(id, parseQuestion(body), TraceContext.requireActor()));
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/questions/{id}")
    public ApiResponse<Map<String, Object>> deleteQuestion(@PathVariable String id) {
        return ApiResponse.ok(evalService.deleteQuestion(id, TraceContext.requireActor()));
    }

    @GetMapping("/failed-samples")
    public ApiResponse<PageResult<Map<String, Object>>> failedSamples(@RequestParam(required = false) String kbId,
                                                                      @RequestParam(required = false) Integer page,
                                                                      @RequestParam(required = false) Integer size) {
        PageQuery pq = PageQuery.of(page, size);
        return ApiResponse.ok(evalService.listFailedSamples(kbId, pq, TraceContext.requireActor()));
    }

    public record PromoteRequest(List<String> ids) {
    }

    @PostMapping("/failed-samples/promote")
    public ApiResponse<List<EvalQuestion>> promote(@RequestBody(required = false) PromoteRequest req) {
        List<String> ids = req == null ? null : req.ids();
        return ApiResponse.ok(evalService.promoteFailedSamples(ids, TraceContext.requireActor()));
    }

    private EvalQuestion parseQuestion(Map<String, Object> m) {
        String id = m.get("id") == null ? null : String.valueOf(m.get("id"));
        String query = m.get("query") == null ? null : String.valueOf(m.get("query"));
        List<String> expectedDocIds = list(m.containsKey("expected_doc_ids") ? m.get("expected_doc_ids") : m.get("expectedDocIds"));
        List<String> expectedChunkIds = list(m.containsKey("expected_chunk_ids") ? m.get("expected_chunk_ids") : m.get("expectedChunkIds"));
        Object snippet = m.containsKey("expected_snippet") ? m.get("expected_snippet") : m.get("expectedSnippet");
        String category = m.get("category") == null ? "SEMANTIC" : String.valueOf(m.get("category")).toUpperCase();
        String note = m.get("note") == null ? null : String.valueOf(m.get("note"));
        String version = m.get("version") == null ? null : String.valueOf(m.get("version"));
        String kbId = m.get("kbId") == null ? (m.get("kb_id") == null ? null : String.valueOf(m.get("kb_id")))
                : String.valueOf(m.get("kbId"));
        return new EvalQuestion(id, version, query, expectedChunkIds, expectedDocIds,
                snippet == null ? null : String.valueOf(snippet), category, note, kbId);
    }

    private List<String> list(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> l) {
            for (Object o : l) {
                out.add(String.valueOf(o));
            }
        }
        return out;
    }

    private Object parse(Object raw) {
        if (raw == null) {
            return null;
        }
        try {
            return Json.mapper().readValue(String.valueOf(raw), Object.class);
        } catch (Exception e) {
            return raw;
        }
    }
}
