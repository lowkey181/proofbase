package com.example.kb.ingest;

import com.example.kb.common.ErrorCode;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.DocumentRevision;
import com.example.kb.domain.DocumentType;
import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import com.example.kb.ingest.parser.ParserRegistry;
import com.example.kb.ingest.validate.ParseGate;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.OpsRepository;
import com.example.kb.observability.MetricsService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * D-07/D-08 解析编排：主解析器 -> 失败切备用解析器 -> 纯图片 PDF 走 OCR -> 解析校验。
 * 部分页面失败会记录缺失页码；整体失败则创建审核任务。
 */
@Service
public class ParseService {

    private static final Logger log = LoggerFactory.getLogger(ParseService.class);

    private final ParserRegistry parsers;
    private final ParseGate parseGate;
    private final OcrService ocrService;
    private final CatalogRepository catalog;
    private final ContentRepository content;
    private final OpsRepository ops;
    private final KbProperties props;
    private final MetricsService metrics;

    public ParseService(ParserRegistry parsers, ParseGate parseGate, OcrService ocrService, CatalogRepository catalog,
                        ContentRepository content, OpsRepository ops, KbProperties props, MetricsService metrics) {
        this.parsers = parsers;
        this.parseGate = parseGate;
        this.ocrService = ocrService;
        this.catalog = catalog;
        this.content = content;
        this.ops = ops;
        this.props = props;
        this.metrics = metrics;
    }

    public record ParseOutcome(String revisionId, String parseStatus, String failureReason, String errorCode,
                               int pageCount, Map<String, Object> ocrMeta, List<String> degradeActions,
                               List<Integer> missingPages, String reviewTaskId) {
    }

    public ParseOutcome parse(DocumentRecord doc, DocumentRevision revision, byte[] bytes, String filename, DocumentType type) {
        Instant now = Instant.now();
        List<String> actions = new ArrayList<>();
        Map<String, Object> parseMeta = new LinkedHashMap<>();
        ParsedDocument parsed = null;
        try {
            try {
                parsed = parsers.parse(type, bytes, filename);
            } catch (Exception primaryError) {
                log.warn("primary parser failed type={} file={} error={}", type, filename, primaryError.toString());
                actions.add("backup_parser");
                metrics.gateFailure("parse", "parser_retry");
                parsed = parsers.backupParse(type, bytes, filename);
                if (parsed == null || parsed.blocks().isEmpty()) {
                    return fail(doc, revision, "PARSER_FAILED: " + primaryError.getMessage(), ErrorCode.INGEST_PARSE_FAILED.name(),
                            actions, Map.of(), null, now);
                }
            }
            if (parsed.blocks().isEmpty() && type == DocumentType.PDF) {
                return runOcrOrFail(doc, revision, bytes, filename, parsed, actions, parseMeta, now);
            }
            if (type == DocumentType.PDF && Boolean.TRUE.equals(parsed.meta() == null ? null : parsed.meta().get("scannedCandidate"))) {
                return runOcrOrFail(doc, revision, bytes, filename, parsed, actions, parseMeta, now);
            }
            if (type == DocumentType.PDF) {
                // 纯图片 / 文本层几乎为空的 PDF -> 走 OCR 分支
                long textChars = parsed.blocks().stream().mapToLong(b -> b.content() == null ? 0 : b.content().replaceAll("\\s+", "").length()).sum();
                if (textChars < Math.max(1, props.getIngest().getMinCharsPerPage())) {
                    return runOcrOrFail(doc, revision, bytes, filename, parsed, actions, parseMeta, now);
                }
            }
            ParseGate.GateResult gate = parseGate.validate(parsed);
            parseMeta.putAll(gate.metrics());
            if (!gate.passed()) {
                if ("NO_TEXT_LAYER".equals(gate.reason()) && type == DocumentType.PDF) {
                    return runOcrOrFail(doc, revision, bytes, filename, parsed, actions, parseMeta, now);
                }
                return fail(doc, revision, gate.reason(), ErrorCode.INGEST_PARSE_GATE_FAILED.name(), actions, parseMeta, null, now);
            }
            List<Integer> missingPages = detectMissingPages(parsed);
            if (!missingPages.isEmpty()) {
                actions.add("partial_pages_missing");
            }
            parseMeta.put("degradeActions", actions);
            parseMeta.put("missingPages", missingPages);
            parseMeta.put("parser", parsed.meta() == null ? null : parsed.meta().get("parser"));
            catalog.updateRevisionParse(revision.id(), "PARSED", "PARSED", null, parsed.pageCount(), parsed, parseMeta, now);
            if (parsed.tables() != null && !parsed.tables().isEmpty()) {
                content.replaceTables(doc.id(), revision.id(), parsed.tables());
            }
            return new ParseOutcome(revision.id(), "PARSED", null, null, parsed.pageCount(), null, actions, missingPages, null);
        } catch (Exception e) {
            log.warn("parse failed revision={} error={}", revision.id(), e.toString());
            return fail(doc, revision, "PARSE_EXCEPTION: " + e.getMessage(), ErrorCode.INGEST_PARSE_FAILED.name(), actions, parseMeta, null, now);
        }
    }

    private ParseOutcome runOcrOrFail(DocumentRecord doc, DocumentRevision revision, byte[] bytes, String filename,
                                      ParsedDocument parsed, List<String> actions, Map<String, Object> parseMeta, Instant now) {
        actions.add("ocr");
        String gt = loadGroundTruth(filename);
        OcrService.OcrResult ocr = ocrService.recognizePdf(bytes, gt);
        Map<String, Object> ocrMeta = new LinkedHashMap<>();
        ocrMeta.put("engine", ocr.engine());
        ocrMeta.put("available", ocr.available());
        ocrMeta.put("confusionRate", ocr.confusionRate());
        ocrMeta.put("expectedChars", ocr.expectedChars());
        ocrMeta.put("correctChars", ocr.correctChars());
        ocrMeta.put("groundTruthProvided", gt != null);
        ocrMeta.put("notes", ocr.notes());
        metrics.increment("kb_ocr_runs", "engine", ocr.engine());
        if (ocr.text() == null || ocr.text().isBlank()) {
            parseMeta.put("ocr", ocrMeta);
            return fail(doc, revision, "OCR_NO_TEXT", ErrorCode.INGEST_PARSE_GATE_FAILED.name(), actions, parseMeta, ocrMeta, now);
        }
        List<ParsedBlock> blocks = new ArrayList<>();
        List<String> pageTexts = ocr.pageTexts();
        if (pageTexts == null || pageTexts.isEmpty()) {
            pageTexts = List.of(ocr.text() == null ? "" : ocr.text());
        }
        int pageNo = 0;
        for (String pageText : pageTexts) {
            pageNo++;
            for (String t : layoutBlocks(pageText)) {
                blocks.add(new ParsedBlock("OCR", pageNo, t));
            }
        }
        int pageCount = Math.max(1, pageTexts.size() > 0 ? pageTexts.size() : (parsed.pageCount() > 0 ? parsed.pageCount() : ocr.pages()));
        ParsedDocument ocrDoc = new ParsedDocument(parsed.title(), DocumentType.PDF, blocks, List.of(), pageCount,
                Map.of("parser", "ocr", "ocrEngine", ocr.engine(), "ocrConfusionRate", ocr.confusionRate(), "layout", "paragraph-block"));
        ParseGate.GateResult gate = parseGate.validate(ocrDoc);
        parseMeta.putAll(gate.metrics());
        parseMeta.put("ocr", ocrMeta);
        if (!gate.passed()) {
            return fail(doc, revision, gate.reason(), ErrorCode.INGEST_PARSE_GATE_FAILED.name(), actions, parseMeta, ocrMeta, now);
        }
        parseMeta.put("degradeActions", actions);
        parseMeta.put("missingPages", List.of());
        catalog.updateRevisionParse(revision.id(), "PARSED", "PARSED", null, pageCount, ocrDoc, parseMeta, now);
        return new ParseOutcome(revision.id(), "PARSED", null, null, pageCount, ocrMeta, actions, List.of(), null);
    }

    /** D-06 版面分析：把每页按阅读顺序拆成段落块，并保留真实页码。 */
    static List<String> layoutBlocks(String pageText) {
        List<String> out = new ArrayList<>();
        if (pageText == null || pageText.isBlank()) {
            return out;
        }
        String normalized = pageText.replace("\r\n", "\n").replace('\r', '\n');
        for (String para : normalized.split("\\n\\s*\\n+")) {
            StringBuilder sb = new StringBuilder();
            for (String line : para.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                if (sb.length() > 0) {
                    char prev = sb.charAt(sb.length() - 1);
                    char next = trimmed.charAt(0);
                    boolean cjk = prev >= '\u4e00' && prev <= '\u9fff' && next >= '\u4e00' && next <= '\u9fff';
                    sb.append(cjk ? "" : " ");
                }
                sb.append(trimmed);
            }
            if (sb.length() > 0) {
                out.add(sb.toString());
            }
        }
        if (out.isEmpty()) {
            out.add(normalized.trim());
        }
        return out;
    }

    private String loadGroundTruth(String filename) {
        try {
            if (filename == null) {
                return null;
            }
            String base = filename.replaceAll("\\.[^.]+$", "");
            Path path = Paths.get(props.getIngest().getGroundTruthDir(), base + ".gt.txt");
            if (Files.exists(path)) {
                return Files.readString(path, StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
            // 真值是可选提供的
        }
        return null;
    }

    private List<Integer> detectMissingPages(ParsedDocument parsed) {
        List<Integer> missing = new ArrayList<>();
        Object raw = parsed.meta() == null ? null : parsed.meta().get("pageCharCounts");
        if (raw instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                int chars = list.get(i) instanceof Number n ? n.intValue() : 0;
                if (chars < props.getIngest().getMinCharsPerPage()) {
                    missing.add(i + 1);
                }
            }
        }
        return missing;
    }

    private ParseOutcome fail(DocumentRecord doc, DocumentRevision revision, String reason, String errorCode,
                              List<String> actions, Map<String, Object> parseMeta, Map<String, Object> ocrMeta, Instant now) {
        Map<String, Object> meta = new LinkedHashMap<>(parseMeta);
        meta.put("degradeActions", actions);
        catalog.updateRevisionParse(revision.id(), "FAILED", "FAILED", reason, null, null, meta, now);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "PARSE_FAIL");
        payload.put("documentId", doc.id());
        payload.put("revisionId", revision.id());
        payload.put("reason", reason);
        payload.put("errorCode", errorCode);
        payload.put("meta", meta);
        String reviewId = ops.insertReview("PARSE_FAIL", "REVISION", revision.id(), payload);
        return new ParseOutcome(revision.id(), "FAILED", reason, errorCode, 0, ocrMeta, actions, List.of(), reviewId);
    }
}
