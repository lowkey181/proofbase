package com.example.kb.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.kb.config.KbProperties;
import org.junit.jupiter.api.Test;

class QueryRewriterTest {

    private static final String CACHE_HISTORY = "用户：缓存击穿是什么？\n"
            + "助手：缓存击穿是单个热点 key 过期瞬间大量并发回源，常见解决方式有互斥锁、逻辑过期等。\n"
            + "用户：穿透呢？\n"
            + "助手：缓存穿透是指查询一个根本不存在的数据，缓存和数据库都没有该数据，常见解决方式有缓存空值、布隆过滤器、参数校验。";

    @Test
    void extractsModelOutputFromJsonOrPlainText() {
        assertThat(QueryRewriter.extractText("{\"rewritten\":\"年假 申请 流程\"}", "rewritten")).isEqualTo("年假 申请 流程");
        assertThat(QueryRewriter.extractText("```json\n{\"hyde\":\"假设答案\"}\n```", "hyde")).isEqualTo("假设答案");
        assertThat(QueryRewriter.extractText("plain rewrite", "rewritten")).isEqualTo("plain rewrite");
        assertThat(QueryRewriter.extractText("{}", "hyde")).isNull();
        assertThat(QueryRewriter.extractText(null, "hyde")).isNull();
    }

    @Test
    void detectsShortReferentialFollowUpsOnly() {
        assertThat(QueryRewriter.isFollowUp("两者的区别", CACHE_HISTORY)).isTrue();
        assertThat(QueryRewriter.isFollowUp("穿透呢？", CACHE_HISTORY)).isTrue();
        assertThat(QueryRewriter.isFollowUp("那缓存击穿呢", CACHE_HISTORY)).isTrue();
        assertThat(QueryRewriter.isFollowUp("Redis 持久化 RDB 和 AOF 有什么区别", CACHE_HISTORY)).isFalse();
        assertThat(QueryRewriter.isFollowUp("缓存穿透是什么？", CACHE_HISTORY)).isFalse();
        assertThat(QueryRewriter.isFollowUp("两者的区别", "")).isFalse();
    }

    @Test
    void deterministicFallbackExpandsReferentialQuestionFromHistory() {
        String rewritten = QueryRewriter.buildStandaloneFallback("两者的区别", CACHE_HISTORY);
        assertThat(rewritten).contains("缓存击穿").contains("缓存穿透");
        String secondTurn = QueryRewriter.buildStandaloneFallback("穿透呢？",
                "用户：缓存击穿是什么？\n助手：缓存击穿是热点 key 过期。");
        assertThat(secondTurn).contains("缓存击穿").contains("穿透");
    }

    @Test
    void contextualRewriteUsesHistoryAndRecordsEntities() {
        KbProperties props = new KbProperties();
        QueryRewriter rewriter = new QueryRewriter(props);
        QueryRewriter.RewriteResult result = rewriter.apply("两者的区别", CACHE_HISTORY);
        assertThat(result.contextUsed()).isTrue();
        assertThat(result.rewritten()).isTrue();
        assertThat(result.retrievalQuery()).contains("缓存击穿").contains("缓存穿透");
        assertThat(result.entities()).contains("缓存击穿", "缓存穿透");
        assertThat(result.originalQuery()).isEqualTo("两者的区别");
    }

    @Test
    void contextualRewriteCanBeDisabled() {
        KbProperties props = new KbProperties();
        props.getRetrieval().setContextualRewriteEnabled(false);
        QueryRewriter rewriter = new QueryRewriter(props);
        QueryRewriter.RewriteResult result = rewriter.apply("两者的区别", CACHE_HISTORY);
        assertThat(result.contextUsed()).isFalse();
        assertThat(result.rewritten()).isFalse();
        assertThat(result.retrievalQuery()).isEqualTo("两者的区别");
    }

    @Test
    void extractsContextualJsonWithEntities() {
        QueryRewriter.ContextualRewrite result = QueryRewriter.extractContextual(
                "{\"rewritten\":\"缓存击穿与缓存穿透的区别\",\"entities\":[\"缓存击穿\",\"缓存穿透\",\"缓存击穿\"]}");
        assertThat(result).isNotNull();
        assertThat(result.rewritten()).isEqualTo("缓存击穿与缓存穿透的区别");
        assertThat(result.entities()).containsExactly("缓存击穿", "缓存穿透");
        assertThat(QueryRewriter.extractContextual("plain standalone query").rewritten()).isEqualTo("plain standalone query");
    }
}
