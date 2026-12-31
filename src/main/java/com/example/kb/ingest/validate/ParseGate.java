package com.example.kb.ingest.validate;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.TextUtil;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import com.example.kb.observability.MetricsService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * D-07 解析校验：每页有效字符数、空白页比例、U+FFFD 比例和页数上限。
 * 与上传校验（D-17）共用同一套 kb.ingest.* 阈值。
 */
@Component
public class ParseGate {

    private final KbProperties props;
    private final MetricsService metrics;

    public ParseGate(KbProperties props, MetricsService metrics) {
        this.props = props;
        this.metrics = metrics;
    }

    public record GateResult(boolean passed, String reason, Map<String, Object> metrics) {
    }

    public GateResult validate(ParsedDocument parsed) {
        KbProperties.Ingest cfg = props.getIngest();
        Map<String, Object> m = new LinkedHashMap<>();
        int pages = Math.max(1, parsed.pageCount());
        int totalChars = 0;
        int replacementChars = 0;
        for (ParsedBlock b : parsed.blocks()) {
            String c = b.content() == null ? "" : b.content();
            totalChars += c.replaceAll("\\s+", "").length();
            for (int i = 0; i < c.length(); i++) {
                if (c.charAt(i) == '\uFFFD') {
                    replacementChars++;
                }
            }
        }
        List<Integer> pageChars = new ArrayList<>();
        Object rawCounts = parsed.meta() == null ? null : parsed.meta().get("pageCharCounts");
        if (rawCounts instanceof List<?> list) {
            for (Object o : list) {
                pageChars.add(o instanceof Number n ? n.intValue() : 0);
            }
        }
        if (pageChars.isEmpty()) {
            int[] counts = new int[pages];
            for (ParsedBlock b : parsed.blocks()) {
                int p = b.pageNo() == null ? 1 : b.pageNo();
                int idx = Math.max(0, Math.min(pages - 1, p - 1));
                counts[idx] += b.content() == null ? 0 : b.content().replaceAll("\\s+", "").length();
            }
            for (int c : counts) {
                pageChars.add(c);
            }
        }
        int blankPages = 0;
        long sumChars = 0;
        for (int c : pageChars) {
            sumChars += c;
            if (c < cfg.getMinCharsPerPage()) {
                blankPages++;
            }
        }
        int actualPages = Math.max(pages, pageChars.size());
        double blankRatio = pageChars.isEmpty() ? 1.0 : (double) blankPages / pageChars.size();
        double avgChars = pageChars.isEmpty() ? 0 : (double) sumChars / pageChars.size();
        double replacementRatio = totalChars == 0 ? 0.0 : (double) replacementChars / totalChars;
        m.put("pageCount", actualPages);
        m.put("totalChars", totalChars);
        m.put("avgCharsPerPage", avgChars);
        m.put("blankPages", blankPages);
        m.put("blankPageRatio", blankRatio);
        m.put("replacementCharRatio", replacementRatio);

        if (actualPages > cfg.getMaxPages()) {
            metrics.gateFailure("parse", "too_many_pages");
            return new GateResult(false, "TOO_MANY_PAGES: " + actualPages + " > " + cfg.getMaxPages(), m);
        }
        if (totalChars == 0) {
            metrics.gateFailure("parse", "no_text");
            return new GateResult(false, "NO_TEXT_LAYER", m);
        }
        if (blankRatio > cfg.getMaxBlankPageRatio()) {
            metrics.gateFailure("parse", "blank_pages");
            return new GateResult(false, "BLANK_PAGE_RATIO: " + String.format("%.3f", blankRatio), m);
        }
        if (replacementRatio > cfg.getMaxReplacementCharRatio()) {
            metrics.gateFailure("parse", "replacement_chars");
            return new GateResult(false, "REPLACEMENT_CHAR_RATIO: " + String.format("%.3f", replacementRatio), m);
        }
        return new GateResult(true, null, m);
    }

    public static int countEffective(String text) {
        return TextUtil.estimateTokens(text);
    }

    public static ErrorCode failureCode() {
        return ErrorCode.INGEST_PARSE_GATE_FAILED;
    }
}
