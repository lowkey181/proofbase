package com.example.kb.chunk;

import com.example.kb.common.TextUtil;
import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** PDF/HTML/TXT 的默认兜底（C-08）：带章节前缀的递归字符切分。 */
@Component
public class RecursiveSectionStrategy implements ChunkStrategy {

    public static final String NAME = "RECURSIVE_SECTION";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<ChunkDraft> chunk(ParsedDocument document, ChunkParams params) {
        List<ChunkDraft> drafts = new ArrayList<>();
        int ordinal = 0;
        for (ParsedBlock block : document.blocks()) {
            String section = block.sectionPath();
            String content = block.content() == null ? "" : block.content().trim();
            if (content.isEmpty()) {
                continue;
            }
            if (TextUtil.estimateTokens(content) <= params.windowTokens()) {
                drafts.add(TextWindowSplitter.draft(ordinal++, TextWindowSplitter.withPrefix(section, content), section, block.pageNo(), null));
            } else {
                for (String w : TextWindowSplitter.windows(content, params.windowTokens(), params.overlapRatio(), params.maxTokens())) {
                    drafts.add(TextWindowSplitter.draft(ordinal++, TextWindowSplitter.withPrefix(section, w), section, block.pageNo(), null));
                }
            }
        }
        return drafts;
    }
}
