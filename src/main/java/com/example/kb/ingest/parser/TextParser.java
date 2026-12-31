package com.example.kb.ingest.parser;

import com.example.kb.domain.DocumentType;
import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** 纯文本解析器：空行分段，类标题行会更新 section_path。 */
@Component
public class TextParser implements DocumentParser {

    private static final Pattern HEADING = Pattern.compile("^\\s*(第[一二三四五六七八九十百千0-9]+[章节条部分篇]|[0-9]+(\\.[0-9]+)*\\s+\\S.{0,40}|[A-Z][A-Z_ ]{3,40})\\s*$");

    @Override
    public DocumentType type() {
        return DocumentType.TEXT;
    }

    @Override
    public ParsedDocument parse(byte[] content, String filename) {
        String text = new String(content, StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        List<ParsedBlock> blocks = new ArrayList<>();
        Deque<String> sections = new ArrayDeque<>();
        String[] title = {null};
        String[] paragraphs = text.split("\\n\\s*\\n");
        for (String raw : paragraphs) {
            String para = raw.trim();
            if (para.isEmpty()) {
                continue;
            }
            String[] lines = para.split("\\n");
            if (lines.length == 1 && HEADING.matcher(para).matches() && para.length() <= 60) {
                while (sections.size() >= 1) {
                    sections.removeLast();
                }
                sections.addLast(para);
                if (title[0] == null) {
                    title[0] = para;
                }
                continue;
            }
            if (title[0] == null) {
                title[0] = lines[0].length() <= 60 ? lines[0] : stripExtension(filename);
            }
            // 超长段落拆开，保持块大小合理
            int maxBlock = 1800;
            if (para.length() <= maxBlock) {
                blocks.add(new ParsedBlock(String.join(" > ", sections), 1, para));
            } else {
                for (int i = 0; i < para.length(); i += maxBlock) {
                    blocks.add(new ParsedBlock(String.join(" > ", sections), 1, para.substring(i, Math.min(para.length(), i + maxBlock))));
                }
            }
        }
        String docTitle = title[0] != null ? title[0] : stripExtension(filename);
        return new ParsedDocument(docTitle, DocumentType.TEXT, blocks, List.of(), 1, Map.of("parser", "text"));
    }

    private String stripExtension(String filename) {
        if (filename == null) {
            return "document";
        }
        int idx = filename.lastIndexOf('.');
        return idx > 0 ? filename.substring(0, idx) : filename;
    }
}
