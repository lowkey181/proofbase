package com.example.kb.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.kb.domain.Intent;
import org.junit.jupiter.api.Test;

/** R-01：意图分类 KEYWORD / SEMANTIC / RELATIONAL。 */
class QueryPreprocessorTest {

    private final QueryPreprocessor preprocessor = new QueryPreprocessor();

    @Test
    void errorCodesAndNumbersAreKeywordIntent() {
        QueryPreprocessor.PreprocessResult r = preprocessor.preprocess("错误码 INGEST_EMPTY_FILE 表示什么含义？");
        assertThat(r.intent()).isEqualTo(Intent.KEYWORD);
        assertThat(r.codeLike()).isTrue();

        QueryPreprocessor.PreprocessResult number = preprocessor.preprocess("2026 年 3 月的活跃用户数是多少？");
        assertThat(number.intent()).isEqualTo(Intent.KEYWORD);
        assertThat(number.codeLike()).isTrue();
    }

    @Test
    void relationQuestionsAreRelationalIntent() {
        assertThat(preprocessor.preprocess("订单服务依赖哪个服务？").intent()).isEqualTo(Intent.RELATIONAL);
        assertThat(preprocessor.preprocess("支付网关和订单服务之间是什么关系？").intent()).isEqualTo(Intent.RELATIONAL);
        assertThat(preprocessor.preprocess("风控服务包含哪些组件？").intent()).isEqualTo(Intent.RELATIONAL);
    }

    @Test
    void naturalLanguageQuestionsAreSemanticIntent() {
        assertThat(preprocessor.preprocess("一线城市出差住宿费每晚限额是多少？").intent()).isEqualTo(Intent.SEMANTIC);
        assertThat(preprocessor.preprocess("新供应商准入需要经过哪些部门评审？").intent()).isEqualTo(Intent.SEMANTIC);
    }

    @Test
    void normalizedQueryCollapsesWhitespaceAndKeepsOriginal() {
        QueryPreprocessor.PreprocessResult r = preprocessor.preprocess("  年假   需要提前几个工作日申请？ ");
        assertThat(r.originalQuery()).isEqualTo("  年假   需要提前几个工作日申请？ ");
        assertThat(r.normalizedQuery()).doesNotContain("  ").startsWith("年假");
    }
}
