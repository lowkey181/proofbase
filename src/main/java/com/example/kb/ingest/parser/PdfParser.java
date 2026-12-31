package com.example.kb.ingest.parser;

import com.example.kb.domain.DocumentType;
import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

/** PDF 文本解析器（PDFBox）。页面级统计写入 meta，供解析校验检查。 */
@Component
public class PdfParser implements DocumentParser {

    private static final Pattern HEADING = Pattern.compile("^\\s*(第[一二三四五六七八九十百千0-9]+[章节条部分篇]|[0-9]+(\\.[0-9]+){0,3}\\s+\\S.{0,40})$");

    @Override
    public DocumentType type() {
        return DocumentType.PDF;
    }

    @Override
    public ParsedDocument parse(byte[] content, String filename) throws Exception {
        try (PDDocument pdf = Loader.loadPDF(content)) {
            int pages = pdf.getNumberOfPages();
            List<ParsedBlock> blocks = new ArrayList<>();
            List<Integer> pageChars = new ArrayList<>();
            int blankPages = 0;
            int imageCount = 0;
            StringBuilder fullText = new StringBuilder();
            Deque<String> sections = new ArrayDeque<>();
            for (int p = 1; p <= pages; p++) {
                org.apache.pdfbox.pdmodel.PDPage page = pdf.getPage(p - 1);
                if (page.getResources() != null) {
                    for (org.apache.pdfbox.cos.COSName name : page.getResources().getXObjectNames()) {
                        try {
                            if (page.getResources().getXObject(name) instanceof org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject) {
                                imageCount++;
                            }
                        } catch (Exception ignored) {
                            // 忽略读不了的 xobject
                        }
                    }
                }
                PDFTextStripper stripper = new PDFTextStripper();
                stripper.setSortByPosition(true);
                stripper.setStartPage(p);
                stripper.setEndPage(p);
                String pageText = stripper.getText(pdf);
                String normalized = pageText.replace("\r\n", "\n").replace('\r', '\n');
                fullText.append(normalized).append('\n');
                int chars = countEffective(normalized);
                pageChars.add(chars);
                if (chars < 20) {
                    blankPages++;
                }
                String[] paragraphs = normalized.split("\\n\\s*\\n");
                for (String para : paragraphs) {
                    String trimmed = para.trim();
                    if (trimmed.isEmpty()) {
                        continue;
                    }
                    for (String line : trimmed.split("\\n")) {
                        String l = line.trim();
                        if (HEADING.matcher(l).matches() && l.length() <= 60) {
                            while (!sections.isEmpty() && sections.size() >= 2) {
                                sections.removeLast();
                            }
                            sections.addLast(l);
                        }
                    }
                    blocks.add(new ParsedBlock(String.join(" > ", sections), p, trimmed));
                }
            }
            String title = stripExtension(filename);
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("parser", "pdfbox");
            meta.put("pageCount", pages);
            meta.put("pageCharCounts", pageChars);
            meta.put("blankPages", blankPages);
            meta.put("totalChars", fullText.length());
            meta.put("textLayerChars", countEffective(fullText.toString()));
            meta.put("imageCount", imageCount);
            // 带图片、文本层又很薄的 PDF 按扫描件处理（D-06 OCR 路由）
            meta.put("scannedCandidate", imageCount > 0 && countEffective(fullText.toString()) < pages * 200);
            return new ParsedDocument(title, DocumentType.PDF, blocks, List.of(), pages, meta);
        }
    }

    static int countEffective(String text) {
        if (text == null) {
            return 0;
        }
        int n = 0;
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                n++;
            }
        }
        return n;
    }

    private static String stripExtension(String filename) {
        if (filename == null) {
            return "document";
        }
        int idx = filename.lastIndexOf('.');
        return idx > 0 ? filename.substring(0, idx) : filename;
    }

    @SuppressWarnings("unused")
    private static String firstMatch(String text, Pattern p) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : null;
    }
}
