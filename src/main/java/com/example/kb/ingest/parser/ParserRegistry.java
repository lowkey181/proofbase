package com.example.kb.ingest.parser;

import com.example.kb.common.KbException;
import com.example.kb.common.ErrorCode;
import com.example.kb.domain.DocumentType;
import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 六个固定解析器的注册表，外加降级路由（D-08）用的兜底抽取路径。 */
@Component
public class ParserRegistry {

    private final Map<DocumentType, DocumentParser> parsers;

    public ParserRegistry(List<DocumentParser> parserList) {
        java.util.EnumMap<DocumentType, DocumentParser> map = new java.util.EnumMap<>(DocumentType.class);
        for (DocumentParser p : parserList) {
            map.put(p.type(), p);
        }
        this.parsers = Map.copyOf(map);
    }

    public ParsedDocument parse(DocumentType type, byte[] content, String filename) throws Exception {
        DocumentParser parser = parsers.get(type);
        if (parser == null) {
            throw new KbException(ErrorCode.INGEST_UNSUPPORTED_TYPE, "没有可用解析器: " + type);
        }
        return parser.parse(content, filename);
    }

    /** 备用解析器：主解析器抛异常时尝试的更轻量的抽取路径（D-08）。 */
    public ParsedDocument backupParse(DocumentType type, byte[] content, String filename) {
        String title = filename == null ? "document" : filename.replaceAll("\\.[^.]+$", "");
        List<ParsedBlock> blocks = new ArrayList<>();
        try {
            if (type == DocumentType.PDF) {
                try (org.apache.pdfbox.pdmodel.PDDocument pdf = org.apache.pdfbox.Loader.loadPDF(content)) {
                    org.apache.pdfbox.text.PDFTextStripper stripper = new org.apache.pdfbox.text.PDFTextStripper();
                    stripper.setSortByPosition(false);
                    String text = stripper.getText(pdf);
                    for (String part : text.split("\\n\\s*\\n")) {
                        if (!part.isBlank()) {
                            blocks.add(new ParsedBlock("", 1, part.trim()));
                        }
                    }
                    return new ParsedDocument(title, type, blocks, List.of(), pdf.getNumberOfPages(),
                            Map.of("parser", "pdfbox-fallback"));
                }
            }
            if (type == DocumentType.HTML) {
                String text = org.jsoup.Jsoup.parse(new String(content, StandardCharsets.UTF_8)).text();
                if (!text.isBlank()) {
                    blocks.add(new ParsedBlock("", 1, text));
                }
                return new ParsedDocument(title, type, blocks, List.of(), 1, Map.of("parser", "jsoup-fallback"));
            }
            if (type == DocumentType.EXCEL) {
                try (org.apache.poi.ss.usermodel.Workbook wb = org.apache.poi.ss.usermodel.WorkbookFactory.create(new java.io.ByteArrayInputStream(content))) {
                    org.apache.poi.ss.usermodel.DataFormatter fmt = new org.apache.poi.ss.usermodel.DataFormatter();
                    for (int si = 0; si < wb.getNumberOfSheets(); si++) {
                        org.apache.poi.ss.usermodel.Sheet sheet = wb.getSheetAt(si);
                        for (org.apache.poi.ss.usermodel.Row row : sheet) {
                            StringBuilder sb = new StringBuilder();
                            for (org.apache.poi.ss.usermodel.Cell cell : row) {
                                String v = fmt.formatCellValue(cell);
                                if (!v.isBlank()) {
                                    sb.append(v).append(" | ");
                                }
                            }
                            if (sb.length() > 0) {
                                blocks.add(new ParsedBlock(sheet.getSheetName(), si + 1, sb.toString().trim()));
                            }
                        }
                    }
                    return new ParsedDocument(title, type, blocks, List.of(), Math.max(1, wb.getNumberOfSheets()),
                            Map.of("parser", "poi-fallback"));
                }
            }
            String text = new String(content, StandardCharsets.UTF_8);
            for (String part : text.split("\\n\\s*\\n")) {
                if (!part.isBlank()) {
                    blocks.add(new ParsedBlock("", 1, part.trim()));
                }
            }
            return new ParsedDocument(title, type, blocks, List.of(), 1, Map.of("parser", "text-fallback"));
        } catch (Exception e) {
            return new ParsedDocument(title, type, List.of(), List.of(), 1, Map.of("parser", "fallback-failed", "error", String.valueOf(e.getMessage())));
        }
    }
}
