package com.example.kb.api;

import com.example.kb.common.Actor;
import com.example.kb.common.ApiResponse;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.common.PageQuery;
import com.example.kb.common.PageResult;
import com.example.kb.common.TraceContext;
import com.example.kb.domain.AclEntry;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.DocumentRevision;
import com.example.kb.build.BuildService;
import com.example.kb.ingest.UploadService;
import com.example.kb.service.DocumentService;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    private final UploadService uploadService;
    private final DocumentService documentService;
    private final BuildService buildService;
    private final com.example.kb.ingest.SourceChangePoller sourceChangePoller;

    public DocumentController(UploadService uploadService, DocumentService documentService, BuildService buildService,
                              com.example.kb.ingest.SourceChangePoller sourceChangePoller) {
        this.uploadService = uploadService;
        this.documentService = documentService;
        this.buildService = buildService;
        this.sourceChangePoller = sourceChangePoller;
    }

    public record UpdateDocumentRequest(String title, List<String> tags, List<AclEntry> acl, Map<String, Object> metadata) {
    }

    @PostMapping
    public ApiResponse<UploadService.UploadResult> upload(@RequestParam("file") MultipartFile file,
                                                          @RequestParam("kbId") String kbId,
                                                          @RequestParam(value = "title", required = false) String title,
                                                          @RequestParam(value = "tags", required = false) String tags) {
        Actor actor = TraceContext.requireActor();
        String filename = file.getOriginalFilename();
        byte[] bytes = readBytes(file);
        return ApiResponse.ok(uploadService.upload(kbId, filename, bytes, title, parseTags(tags), actor));
    }

    @GetMapping("/{id}")
    public ApiResponse<DocumentService.DocumentDetail> get(@PathVariable String id) {
        return ApiResponse.ok(documentService.get(id, TraceContext.requireActor()));
    }

    @PutMapping("/{id}")
    public ApiResponse<DocumentRecord> update(@PathVariable String id, @RequestBody UpdateDocumentRequest req) {
        return ApiResponse.ok(documentService.update(id, req.title(), req.tags(), req.acl(), req.metadata(),
                TraceContext.requireActor()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Map<String, Object>> delete(@PathVariable String id) {
        return ApiResponse.ok(documentService.delete(id, TraceContext.requireActor()));
    }

    @PostMapping("/{id}/revisions")
    public ApiResponse<UploadService.UploadResult> newRevision(@PathVariable String id,
                                                               @RequestParam("file") MultipartFile file) {
        Actor actor = TraceContext.requireActor();
        return ApiResponse.ok(uploadService.uploadNewVersion(id, file.getOriginalFilename(), readBytes(file), actor));
    }

    @GetMapping("/{id}/revisions")
    public ApiResponse<PageResult<DocumentRevision>> revisions(@PathVariable String id,
                                                               @RequestParam(required = false) Integer page,
                                                               @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(documentService.listRevisions(id, TraceContext.requireActor(), PageQuery.of(page, size)));
    }

    @GetMapping("/{id}/chunks")
    public ApiResponse<List<Chunk>> chunks(@PathVariable String id) {
        return ApiResponse.ok(documentService.chunks(id, TraceContext.requireActor()));
    }

    @GetMapping("/{id}/revisions/{revisionId}/chunks")
    public ApiResponse<List<Chunk>> revisionChunks(@PathVariable String id, @PathVariable String revisionId) {
        return ApiResponse.ok(documentService.chunksByRevision(id, revisionId, TraceContext.requireActor()));
    }

    @GetMapping("/{id}/raw")
    public ApiResponse<Map<String, Object>> raw(@PathVariable String id,
                                                @RequestParam(required = false) String revisionId) {
        return ApiResponse.ok(documentService.rawText(id, revisionId, TraceContext.requireActor()));
    }

    @PostMapping("/{id}/revisions/{revisionId}/reparse")
    public ApiResponse<com.example.kb.ingest.ParseService.ParseOutcome> reparse(@PathVariable String id,
                                                                               @PathVariable String revisionId) {
        return ApiResponse.ok(documentService.reparse(id, revisionId, TraceContext.requireActor()));
    }

    @PostMapping("/{id}/source-sync")
    public ApiResponse<Map<String, Object>> sourceSync(@PathVariable String id) {
        Actor actor = TraceContext.requireActor();
        DocumentRecord doc = documentService.requireWritable(id, actor);
        return ApiResponse.ok(sourceChangePoller.checkDocument(doc, actor));
    }

    @PostMapping("/{id}/rebuild")
    public ResponseEntity<ApiResponse<Map<String, Object>>> rebuild(@PathVariable String id) {
        String taskId = buildService.rebuildDocument(id, TraceContext.requireActor());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.ok(Map.of("buildTaskId", taskId)));
    }

    private byte[] readBytes(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new KbException(ErrorCode.STORAGE_UNAVAILABLE, "读取上传文件失败: " + e.getMessage(), e);
        }
    }

    private List<String> parseTags(String tags) {
        if (tags == null || tags.isBlank()) {
            return List.of();
        }
        String trimmed = tags.trim();
        if (trimmed.startsWith("[")) {
            return com.example.kb.common.Json.toStringList(trimmed);
        }
        List<String> out = new ArrayList<>();
        Arrays.stream(trimmed.split(",")).map(String::trim).filter(s -> !s.isEmpty()).forEach(out::add);
        return out;
    }
}
