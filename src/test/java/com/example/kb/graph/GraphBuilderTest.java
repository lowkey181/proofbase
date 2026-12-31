package com.example.kb.graph;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class GraphBuilderTest {

    @Test
    void rejectsSentenceFragmentsAndTruncatedNames() {
        assertThat(GraphBuilder.isValidEntityName("上的")).isFalse();
        assertThat(GraphBuilder.isValidEntityName("是空")).isFalse();
        assertThat(GraphBuilder.isValidEntityName("互不")).isFalse();
        assertThat(GraphBuilder.isValidEntityName("太大")).isFalse();
        assertThat(GraphBuilder.isValidEntityName("的多个")).isFalse();
        assertThat(GraphBuilder.isValidEntityName("以前")).isFalse();
        assertThat(GraphBuilder.isValidEntityName("因为")).isFalse();
        assertThat(GraphBuilder.isValidEntityName("反对者指出它")).isFalse();
        assertThat(GraphBuilder.isValidEntityName("时钟可靠和不会长时间")).isFalse();
        assertThat(GraphBuilder.isValidEntityName("最常踩的坑是同类内部调用绕过代理")).isFalse();
        assertThat(GraphBuilder.isValidEntityName("提交后")).isFalse();
        assertThat(GraphBuilder.isValidEntityName("a".repeat(31))).isFalse();
        assertThat(GraphBuilder.isValidEntityName("12345")).isFalse();
    }

    @Test
    void acceptsCompleteNounPhrases() {
        assertThat(GraphBuilder.isValidEntityName("隐式类型转换")).isTrue();
        assertThat(GraphBuilder.isValidEntityName("索引失效")).isTrue();
        assertThat(GraphBuilder.isValidEntityName("消息重复消费")).isTrue();
        assertThat(GraphBuilder.isValidEntityName("Redis")).isTrue();
        assertThat(GraphBuilder.isValidEntityName("Spring 框架")).isFalse(); // 空格不属于单个实体 token
        assertThat(GraphBuilder.isValidEntityName("Spring框架")).isTrue();
    }

    @Test
    void trimsLeadingAndTrailingParticles() {
        assertThat(GraphBuilder.cleanName("但反对者指出它")).isEqualTo("反对者指出它");
        assertThat(GraphBuilder.cleanName("主键乱序会")).isEqualTo("主键乱序");
        assertThat(GraphBuilder.cleanName("网络停顿可能")).isEqualTo("网络停顿");
        assertThat(GraphBuilder.cleanName("重试会")).isEqualTo("重试");
    }
}
