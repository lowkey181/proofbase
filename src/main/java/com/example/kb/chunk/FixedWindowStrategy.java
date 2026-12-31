package com.example.kb.chunk;

import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** 固定窗口切分，支持配置重叠长度（C-03）。 */
@Component
public class FixedWindowStrategy implements ChunkStrategy {

    public static final String NAME = "FIXED_WINDOW";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<ChunkDraft> chunk(ParsedDocument document, ChunkParams params) {
        List<ChunkDraft> drafts = new ArrayList<>();
        int ordinal = 0;
        for (ParsedBlock block : document.blocks()) {
            for (String w : TextWindowSplitter.windows(block.content(), params.windowTokens(), params.overlapRatio(), params.maxTokens())) {
                drafts.add(TextWindowSplitter.draft(ordinal++, w, block.sectionPath(), block.pageNo(), null));
            }
        }
        return drafts;
    }
}
