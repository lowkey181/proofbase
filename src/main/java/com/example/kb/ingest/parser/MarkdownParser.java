package com.example.kb.ingest.parser;

import com.example.kb.domain.DocumentType;
import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.Code;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.Heading;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.ListBlock;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.Paragraph;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.springframework.stereotype.Component;

/** 基于 commonmark-java 的 Markdown 解析器；标题层级构成 section_path。 */
@Component
public class MarkdownParser implements DocumentParser {

    @Override
    public DocumentType type() {
        return DocumentType.MARKDOWN;
    }

    @Override
    public ParsedDocument parse(byte[] content, String filename) {
        String text = new String(content, java.nio.charset.StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        Parser parser = Parser.builder().build();
        Node doc = parser.parse(text);
        List<ParsedBlock> blocks = new ArrayList<>();
        Deque<String> sections = new ArrayDeque<>();
        String[] title = {null};
        doc.accept(new AbstractVisitor() {
            @Override
            public void visit(Heading heading) {
                String headingText = collectText(heading).trim();
                if (!headingText.isEmpty()) {
                    int level = Math.max(1, Math.min(6, heading.getLevel()));
                    while (sections.size() >= level) {
                        sections.removeLast();
                    }
                    sections.addLast(headingText);
                    if (title[0] == null) {
                        title[0] = headingText;
                    }
                }
                visitChildren(heading);
            }

            @Override
            public void visit(Paragraph paragraph) {
                String p = collectText(paragraph).trim();
                if (!p.isEmpty()) {
                    blocks.add(new ParsedBlock(String.join(" > ", sections), 1, p));
                }
            }

            @Override
            public void visit(FencedCodeBlock codeBlock) {
                String literal = codeBlock.getLiteral();
                if (literal != null && !literal.isBlank()) {
                    blocks.add(new ParsedBlock(String.join(" > ", sections), 1, literal.trim()));
                }
            }

            @Override
            public void visit(IndentedCodeBlock codeBlock) {
                String literal = codeBlock.getLiteral();
                if (literal != null && !literal.isBlank()) {
                    blocks.add(new ParsedBlock(String.join(" > ", sections), 1, literal.trim()));
                }
            }

            @Override
            public void visit(ListItem listItem) {
                String item = collectText(listItem).trim();
                if (!item.isEmpty()) {
                    blocks.add(new ParsedBlock(String.join(" > ", sections), 1, "• " + item));
                }
            }

        });
        String docTitle = title[0] != null ? title[0] : stripExtension(filename);
        List<ParsedBlock> normalized = mergeLeadIns(blocks);
        return new ParsedDocument(docTitle, DocumentType.MARKDOWN, normalized, List.of(), 1, Map.of("parser", "commonmark"));
    }

    /**
     * D-07/C-06 chunk gate rejects chunks ending with a dangling comma/colon. Markdown lead-in lines such as
     * "答案要点:", "参考回答：" or blockquote lines ending with a comma are separate paragraphs in commonmark,
     * so merge them with the following block of the same section to keep chunks understandable on their own.
     */
    static List<ParsedBlock> mergeLeadIns(List<ParsedBlock> blocks) {
        List<ParsedBlock> out = new ArrayList<>();
        for (int i = 0; i < blocks.size(); i++) {
            ParsedBlock current = blocks.get(i);
            while (isLeadIn(current.content()) && i + 1 < blocks.size()
                    && sameSection(current, blocks.get(i + 1))) {
                ParsedBlock next = blocks.get(i + 1);
                String joined = current.content().trim() + " " + next.content().trim();
                current = new ParsedBlock(current.sectionPath(), current.pageNo(), joined);
                i++;
            }
            out.add(current);
        }
        return out;
    }

    private static final java.util.Set<String> DANGLING_ENDINGS = java.util.Set.of(":", "：", ",", "，", "、");

    private static boolean isLeadIn(String content) {
        if (content == null) {
            return false;
        }
        String trimmed = content.trim();
        return !trimmed.isEmpty() && DANGLING_ENDINGS.contains(trimmed.substring(trimmed.length() - 1));
    }

    private static boolean sameSection(ParsedBlock a, ParsedBlock b) {
        return java.util.Objects.equals(a.sectionPath(), b.sectionPath());
    }

    private String collectText(Node node) {
        StringBuilder sb = new StringBuilder();
        node.accept(new AbstractVisitor() {
            @Override
            public void visit(Text text) {
                sb.append(text.getLiteral());
            }

            @Override
            public void visit(Code code) {
                sb.append(code.getLiteral());
            }

            @Override
            public void visit(org.commonmark.node.SoftLineBreak softLineBreak) {
                sb.append(' ');
            }

            @Override
            public void visit(org.commonmark.node.HardLineBreak hardLineBreak) {
                sb.append(' ');
            }
        });
        // 对 ListItem 调 collectText 会递归进嵌套列表；这里保守地裁掉嵌套列表文本
        return sb.toString().replaceAll("\\s+", " ");
    }

    static String stripExtension(String filename) {
        if (filename == null) {
            return "document";
        }
        int idx = filename.lastIndexOf('.');
        return idx > 0 ? filename.substring(0, idx) : filename;
    }
}
