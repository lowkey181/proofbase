package com.example.kb.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class ExactMatchProbeTest {

    @Test
    void naturalLanguageQuestionIsNotTreatedAsAnExactProbe() {
        assertThat(RetrievalService.exactProbes("MySQL 的事务隔离级别有哪些?")).isEmpty();
    }

    @Test
    void identifierLikeQueriesAndCodeTokensAreStillExtracted() {
        assertThat(RetrievalService.exactProbes("ERR-1001")).contains("ERR-1001");
        assertThat(RetrievalService.exactProbes("错误码 ERR-1001 怎么处理")).contains("ERR-1001");
    }

    @Test
    void sectionPrefixDoesNotTriggerContentProbe() {
        String chunk = "【Java 后端面试题整理 > Q6. MySQL 的事务隔离级别有哪些?默认是哪个?】答案表格";
        assertThat(RetrievalService.containsAnyProbe(chunk, List.of("MySQL 的事务隔离级别有哪些?"))).isFalse();
        assertThat(RetrievalService.containsAnyProbe("【Q6】错误码 ERR-1001", List.of("ERR-1001"))).isTrue();
    }
}
