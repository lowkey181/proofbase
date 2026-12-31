package com.example.kb.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** D-06：OCR 版面分析按阅读顺序把每页拆成段落块。 */
class ParseLayoutTest {

    @Test
    void layoutBlocksGroupsLinesByParagraphAndHandlesCjk() {
        String page = "第一段第一行\r\n第一段第二行\r\n\r\n第二段内容\n\n\n第三段。";
        var blocks = ParseService.layoutBlocks(page);
        assertThat(blocks).containsExactly("第一段第一行第一段第二行", "第二段内容", "第三段。");
        assertThat(ParseService.layoutBlocks("   ")).isEmpty();
    }
}
