package com.example.kb.chunk;

import com.example.kb.common.TextUtil;
import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * C-04 结构化条款切分：每个条款/章节一个分块，例外条件与其修饰的条款放在同一分块里
 * （不单独拆成例外分块）。
 */
@Component
public class StructuralClauseStrategy implements ChunkStrategy {

    public static final String NAME = "STRUCTURAL_CLAUSE";
    private static final List<String> EXCEPTION_MARKERS = List.of("例外", "除外", "除非", "但书", "但是", "但若", "不适用", "特殊情况");

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<ChunkDraft> chunk(ParsedDocument document, ChunkParams params) {
        // 按 sectionPath 把连续的块分到一组
        Map<String, List<ParsedBlock>> grouped = new LinkedHashMap<>();
        List<String> order = new ArrayList<>();
        String currentSection = "";
        for (ParsedBlock block : document.blocks()) {
            String section = block.sectionPath() == null ? "" : block.sectionPath();
            boolean exceptionBlock = isException(block.content());
            if (exceptionBlock && !order.isEmpty()) {
                // 例外段落挂到前一个条款组，即使解析器把它归到了新标题下
                section = currentSection;
            }
            if (!grouped.containsKey(section)) {
                grouped.put(section, new ArrayList<>());
                order.add(section);
            }
            grouped.get(section).add(block);
            if (!exceptionBlock) {
                currentSection = section;
            }
        }
        List<ChunkDraft> drafts = new ArrayList<>();
        int ordinal = 0;
        for (String section : order) {
            List<ParsedBlock> blocks = grouped.get(section);
            if (blocks == null || blocks.isEmpty()) {
                continue;
            }
            StringBuilder sb = new StringBuilder();
            for (ParsedBlock b : blocks) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(b.content().trim());
            }
            String text = sb.toString();
            Integer pageNo = blocks.get(0).pageNo();
            if (TextUtil.estimateTokens(text) <= params.maxTokens()) {
                drafts.add(TextWindowSplitter.draft(ordinal++, TextWindowSplitter.withPrefix(section, text), section, pageNo, null));
            } else {
                for (String piece : splitClauseKeepingExceptions(text, section, params)) {
                    drafts.add(TextWindowSplitter.draft(ordinal++, TextWindowSplitter.withPrefix(section, piece), section, pageNo, null));
                }
            }
        }
        return drafts;
    }

    private List<String> splitClauseKeepingExceptions(String text, String section, ChunkParams params) {
        List<String> sentences = TextUtil.splitSentences(text);
        List<String> out = new ArrayList<>();
        List<String> buffer = new ArrayList<>();
        int tokens = 0;
        for (String s : sentences) {
            int st = TextUtil.estimateTokens(s);
            boolean exception = isException(s);
            if (!buffer.isEmpty() && tokens + st > params.maxTokens()) {
                if (exception) {
                    // 把缓冲区里最后一句连同例外一起移到下一个分块，保证上下文完整
                    String context = buffer.remove(buffer.size() - 1);
                    out.add(String.join(" ", buffer));
                    buffer = new ArrayList<>();
                    buffer.add(context);
                    buffer.add(s);
                    tokens = TextUtil.estimateTokens(context) + st;
                } else {
                    out.add(String.join(" ", buffer));
                    buffer = new ArrayList<>();
                    buffer.add(s);
                    tokens = st;
                }
            } else {
                buffer.add(s);
                tokens += st;
            }
        }
        if (!buffer.isEmpty()) {
            out.add(String.join(" ", buffer));
        }
        // 只有单个例外分块仍然超长时才强行拆分
        List<String> finalOut = new ArrayList<>();
        for (String piece : out) {
            if (TextUtil.estimateTokens(piece) > params.maxTokens()) {
                finalOut.addAll(TextWindowSplitter.hardSplit(piece, params.maxTokens()));
            } else {
                finalOut.add(piece);
            }
        }
        return finalOut;
    }

    public static boolean isException(String text) {
        if (text == null) {
            return false;
        }
        String head = text.trim();
        if (head.length() > 30) {
            head = head.substring(0, 30);
        }
        for (String marker : EXCEPTION_MARKERS) {
            if (head.contains(marker)) {
                return true;
            }
        }
        return false;
    }
}
