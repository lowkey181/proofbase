package com.example.kb.chunk;

import com.example.kb.common.TextUtil;
import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** Excel/CSV 的行记录策略：解析出来的每一行本身就是带表头的完整记录。 */
@Component
public class RowRecordStrategy implements ChunkStrategy {

    public static final String NAME = "ROW_RECORD";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<ChunkDraft> chunk(ParsedDocument document, ChunkParams params) {
        List<ChunkDraft> drafts = new ArrayList<>();
        int ordinal = 0;
        for (ParsedBlock block : document.blocks()) {
            String content = block.content() == null ? "" : block.content().trim();
            if (content.isEmpty()) {
                continue;
            }
            if (TextUtil.estimateTokens(content) <= params.maxTokens()) {
                drafts.add(TextWindowSplitter.draft(ordinal++, content, block.sectionPath(), block.pageNo(), null));
            } else {
                for (String w : TextWindowSplitter.hardSplit(content, params.maxTokens())) {
                    drafts.add(TextWindowSplitter.draft(ordinal++, w, block.sectionPath(), block.pageNo(), null));
                }
            }
        }
        return drafts;
    }
}
