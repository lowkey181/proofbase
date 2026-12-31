package com.example.kb.chunk;

import com.example.kb.common.TextUtil;
import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * C-04 父子分块：父分块保存完整条款（子分块命中后返回），子分块是更小的索引窗口，
 * 通过 parent_chunk_id 关联到父分块。两者都作为草稿产出；
 * chunker 按 ordinal 标记父子关系。
 */
@Component
public class ParentChildStrategy implements ChunkStrategy {

    public static final String NAME = "PARENT_CHILD";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<ChunkDraft> chunk(ParsedDocument document, ChunkParams params) {
        List<ChunkDraft> parents = new ArrayList<>();
        List<ChunkDraft> children = new ArrayList<>();
        int parentOrdinal = 0;
        for (ParsedBlock block : document.blocks()) {
            String section = block.sectionPath();
            String text = block.content() == null ? "" : block.content().trim();
            if (text.isEmpty()) {
                continue;
            }
            // 父分块不超过 maxTokens；超大的块拆成多个父分块
            List<String> parentTexts = new ArrayList<>();
            if (TextUtil.estimateTokens(text) <= params.maxTokens()) {
                parentTexts.add(text);
            } else {
                parentTexts.addAll(TextWindowSplitter.windows(text, params.maxTokens(), 0.0, params.maxTokens()));
            }
            for (String parentText : parentTexts) {
                int currentParent = parentOrdinal++;
                parents.add(TextWindowSplitter.draft(currentParent, TextWindowSplitter.withPrefix(section, parentText),
                        section, block.pageNo(), null));
                List<String> childTexts = TextWindowSplitter.windows(parentText, params.windowTokens(), params.overlapRatio(), params.maxTokens());
                for (String child : childTexts) {
                    children.add(TextWindowSplitter.draft(-1, TextWindowSplitter.withPrefix(section, child),
                            section, block.pageNo(), currentParent));
                }
            }
        }
        List<ChunkDraft> all = new ArrayList<>();
        int ordinal = 0;
        for (ChunkDraft p : parents) {
            all.add(new ChunkDraft(ordinal++, p.content(), p.sectionPath(), p.pageNo(), null, p.tokenCount()));
        }
        for (ChunkDraft c : children) {
            all.add(new ChunkDraft(ordinal++, c.content(), c.sectionPath(), c.pageNo(), c.parentOrdinal(), c.tokenCount()));
        }
        return all;
    }
}
