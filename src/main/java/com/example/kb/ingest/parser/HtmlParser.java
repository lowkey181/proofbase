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
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Component;

/** HTML 解析器（jsoup）：h1-h6 构成 section_path，p/li/td 作为块。 */
@Component
public class HtmlParser implements DocumentParser {

    @Override
    public DocumentType type() {
        return DocumentType.HTML;
    }

    @Override
    public ParsedDocument parse(byte[] content, String filename) {
        String html = new String(content, StandardCharsets.UTF_8);
        org.jsoup.nodes.Document doc = Jsoup.parse(html, filename == null ? "" : filename);
        doc.select("script, style, noscript").remove();
        String title = doc.title() == null || doc.title().isBlank() ? stripExtension(filename) : doc.title().trim();
        List<ParsedBlock> blocks = new ArrayList<>();
        Deque<String> sections = new ArrayDeque<>();
        org.jsoup.nodes.Element body = doc.body() != null ? doc.body() : doc;
        walk(body, sections, blocks);
        return new ParsedDocument(title, DocumentType.HTML, blocks, List.of(), 1, Map.of("parser", "jsoup"));
    }

    private void walk(Element parent, Deque<String> sections, List<ParsedBlock> blocks) {
        for (Element el : parent.children()) {
            String tag = el.tagName().toLowerCase();
            if (tag.matches("h[1-6]")) {
                int level = tag.charAt(1) - '0';
                String text = el.text().trim();
                if (!text.isEmpty()) {
                    while (sections.size() >= level) {
                        sections.removeLast();
                    }
                    sections.addLast(text);
                }
            } else if (tag.equals("p") || tag.equals("li") || tag.equals("td") || tag.equals("th")
                    || tag.equals("blockquote") || tag.equals("pre") || tag.equals("dt") || tag.equals("dd")) {
                String text = el.text().trim();
                if (!text.isEmpty()) {
                    blocks.add(new ParsedBlock(String.join(" > ", sections), 1, text));
                }
            } else {
                walk(el, sections, blocks);
            }
        }
        // 刻意忽略块元素之外的直接文本节点，避免内容重复
        if (parent.children().isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (Node n : parent.childNodes()) {
                if (n instanceof TextNode t) {
                    sb.append(t.text());
                }
            }
            String text = sb.toString().trim();
            if (!text.isEmpty()) {
                blocks.add(new ParsedBlock(String.join(" > ", sections), 1, text));
            }
        }
    }

    private String stripExtension(String filename) {
        if (filename == null) {
            return "document";
        }
        int idx = filename.lastIndexOf('.');
        return idx > 0 ? filename.substring(0, idx) : filename;
    }
}
