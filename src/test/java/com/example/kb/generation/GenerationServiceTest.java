package com.example.kb.generation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class GenerationServiceTest {

    private static final String HISTORY = "用户：缓存击穿是什么？\n助手：击穿是热点 key 过期。\n用户：穿透呢？\n助手：缓存穿透是指查询不存在的数据。";

    @Test
    void extractsPartialAnswerAcrossChunksAndEscapes() {
        assertThat(GenerationService.extractPartialAnswer("{\"answer\":\"你好")).isEqualTo("你好");
        String complete = "{\"answer\":\"**缓存穿透**：查询 [1]\\n- 列表\",\"citations\":[1],\"insufficientEvidence\":false}";
        assertThat(GenerationService.extractPartialAnswer(complete)).isEqualTo("**缓存穿透**：查询 [1]\n- 列表");
        assertThat(GenerationService.extractPartialAnswer("{\"answer\":\"a\\n\\u4e2d")).isEqualTo("a\n中");
        assertThat(GenerationService.extractPartialAnswer("{\"answer\":\"a\\u4e")).isEqualTo("a");
        assertThat(GenerationService.extractPartialAnswer("not json")).isNull();
    }

    @Test
    void stripsCitationMarkersFromRefusalText() {
        assertThat(GenerationService.stripCitationMarkers("证据不足 [1][2]，证据涉及 RDB/AOF [4]。"))
                .isEqualTo("证据不足，证据涉及 RDB/AOF。");
    }

    @Test
    void repairQueryCombinesFallbackTopicsAndHistorySnippet() {
        String repair = GenerationService.buildRepairQuery("两者的区别", HISTORY, 1000);
        assertThat(repair).contains("缓存击穿").contains("缓存穿透").contains("用户：");
        String truncated = GenerationService.buildRepairQuery("两者的区别", HISTORY, 8);
        assertThat(truncated.length()).isLessThanOrEqualTo(8);
    }
}
