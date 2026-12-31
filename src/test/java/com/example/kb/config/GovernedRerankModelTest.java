package com.example.kb.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GovernedRerankModelTest {

    private static KbProperties.ModelProps props(String provider, String baseUrl) {
        KbProperties.ModelProps p = new KbProperties.ModelProps();
        p.setProvider(provider);
        p.setName("qwen3.7-text-rerank");
        p.setBaseUrl(baseUrl);
        return p;
    }

    @Test
    void dashScopeCompatibleBaseUrlIsTranslatedToNativeRerankApi() {
        KbProperties.ModelProps p = props("http", "https://dashscope.aliyuncs.com/compatible-mode/v1");
        assertThat(GovernedRerankModel.HttpReranker.endpointUrl(p))
                .isEqualTo("https://dashscope.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank");

        Map<String, Object> body = GovernedRerankModel.HttpReranker.requestBody(p, "隔离级别", List.of("A", "B"), true);
        assertThat(body).containsKeys("model", "input", "parameters").doesNotContainKey("query");
        assertThat(body.get("input")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("query", "隔离级别")
                .containsEntry("documents", List.of("A", "B"));

        Map<String, Object> resp = Map.of("output", Map.of("results", List.of(
                Map.of("index", 0, "relevance_score", 0.86),
                Map.of("index", 1, "relevance_score", 0.0004))));
        List<Double> scores = GovernedRerankModel.HttpReranker.parseScores(resp, 2, true);
        assertThat(scores).containsExactly(0.86, 0.0004);
    }

    @Test
    void genericProviderStillUsesOpenAiCompatibleRerankContract() {
        KbProperties.ModelProps p = props("http", "https://api.siliconflow.cn/v1/");
        assertThat(GovernedRerankModel.HttpReranker.endpointUrl(p)).isEqualTo("https://api.siliconflow.cn/v1/rerank");

        Map<String, Object> body = GovernedRerankModel.HttpReranker.requestBody(p, "q", List.of("A"), false);
        assertThat(body).containsEntry("query", "q").containsEntry("documents", List.of("A")).containsEntry("model", "qwen3.7-text-rerank");

        Map<String, Object> resp = Map.of("results", List.of(
                Map.of("index", 1, "relevance_score", 0.7),
                Map.of("index", 0, "relevance_score", 0.2)));
        assertThat(GovernedRerankModel.HttpReranker.parseScores(resp, 2, false)).containsExactly(0.2, 0.7);
    }

    @Test
    void localProviderUsesLocalModelTagEvenWhenRemoteNameIsConfigured() {
        KbProperties.ModelProps p = props("local", "");
        p.setKind("rerank");
        p.setVersion("2");
        assertThat(p.effectiveName()).isEqualTo("local-rerank");
        assertThat(p.versionTag()).isEqualTo("local-rerank@2");

        p.setProvider("http");
        assertThat(p.versionTag()).isEqualTo("qwen3.7-text-rerank@2");
    }
}
