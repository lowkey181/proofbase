package com.example.kb.config;

import com.example.kb.common.Json;
import com.example.kb.common.TextUtil;
import com.example.kb.observability.MetricsService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 受治理的重排模型（E-09）：远程 HTTP rerank 或本地 reranker，带超时/重试/熔断。 */
public class GovernedRerankModel implements RerankModel {

    private final RerankModel delegate;
    private final KbProperties.ModelProps props;
    private final ResilientCaller caller;
    private final MetricsService metrics;
    private final HttpModelClient http;

    public GovernedRerankModel(KbProperties.ModelProps props, ResilientCaller caller, MetricsService metrics) {
        this.props = props;
        this.caller = caller;
        this.metrics = metrics;
        this.http = new HttpModelClient(Duration.ofSeconds(5));
        if (props.isLocal()) {
            this.delegate = new Local(props.versionTag());
        } else {
            this.delegate = new HttpReranker(props, http);
        }
    }

    @Override
    public List<Double> score(String query, List<String> passages) {
        long start = System.nanoTime();
        int tokens = TextUtil.estimateTokens(query) + passages.stream().mapToInt(TextUtil::estimateTokens).sum();
        List<Double> result;
        try {
            result = caller.call("rerank", () -> delegate.score(query, passages));
        } catch (RuntimeException e) {
            if (metrics != null) {
                metrics.recordModelCall("rerank", modelTag(), false, Duration.ofNanos(System.nanoTime() - start),
                        tokens, 0, 0.0);
            }
            throw e;
        }
        Duration latency = Duration.ofNanos(System.nanoTime() - start);
        if (metrics != null) {
            metrics.recordModelCall("rerank", modelTag(), true, latency, tokens, 0, tokens / 1000.0 * props.getPriceInputPer1k());
        }
        return result;
    }

    @Override
    public String modelTag() {
        return props.versionTag();
    }

    static class HttpReranker implements RerankModel {
        private final KbProperties.ModelProps props;
        private final HttpModelClient http;

        HttpReranker(KbProperties.ModelProps props, HttpModelClient http) {
            this.props = props;
            this.http = http;
        }

        @Override
        @SuppressWarnings("unchecked")
        public List<Double> score(String query, List<String> passages) {
            boolean dashScope = isDashScope(props.getBaseUrl());
            String url = endpointUrl(props);
            Map<String, Object> body = requestBody(props, query, passages, dashScope);
            Map<String, Object> resp = Json.toMap(http.postJson(url, props.getApiKey(), body, props.getTimeout()));
            return parseScores(resp, passages.size(), dashScope);
        }

        static String endpointUrl(KbProperties.ModelProps props) {
            String base = props.getBaseUrl() == null ? "" : props.getBaseUrl().replaceAll("/+$", "");
            String endpoint = props.getEndpoint() == null ? "" : props.getEndpoint().trim();
            if (isDashScope(base)) {
                // 阿里云百炼（DashScope）：rerank 只在原生 API 上提供，
                // /compatible-mode/v1 下没有。两种 base URL 都接受，统一转成原生协议调用。
                return dashScopeRerankUrl(base);
            }
            if (!endpoint.isEmpty() && !endpoint.startsWith("/")) {
                endpoint = "/" + endpoint;
            }
            return base + (endpoint.isEmpty() ? "/rerank" : endpoint);
        }

        static Map<String, Object> requestBody(KbProperties.ModelProps props, String query, List<String> passages,
                                               boolean dashScope) {
            if (dashScope) {
                Map<String, Object> input = new java.util.LinkedHashMap<>();
                input.put("query", query);
                input.put("documents", passages);
                Map<String, Object> parameters = new java.util.LinkedHashMap<>();
                parameters.put("return_documents", false);
                Map<String, Object> body = new java.util.LinkedHashMap<>();
                body.put("model", props.getName());
                body.put("input", input);
                body.put("parameters", parameters);
                return body;
            }
            return Map.of("model", props.getName(), "query", query, "documents", passages);
        }

        @SuppressWarnings("unchecked")
        static List<Double> parseScores(Map<String, Object> resp, int count, boolean dashScope) {
            List<Double> scores = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                scores.add(0.0);
            }
            Object results = resp.get("results");
            if (dashScope && resp.get("output") instanceof Map<?, ?> output && output.get("results") != null) {
                results = output.get("results");
            }
            if (results instanceof List<?> list) {
                for (Object o : list) {
                    Map<String, Object> m = (Map<String, Object>) o;
                    int index = ((Number) m.getOrDefault("index", 0)).intValue();
                    double score = ((Number) m.getOrDefault("relevance_score", m.getOrDefault("score", 0.0))).doubleValue();
                    if (index >= 0 && index < scores.size()) {
                        scores.set(index, score);
                    }
                }
            }
            return scores;
        }

        static boolean isDashScope(String baseUrl) {
            if (baseUrl == null) {
                return false;
            }
            String u = baseUrl.toLowerCase(java.util.Locale.ROOT);
            return u.contains("dashscope.aliyuncs.com") || u.contains("dashscope-intl.aliyuncs.com");
        }

        static String dashScopeRerankUrl(String baseUrl) {
            String host = baseUrl == null ? "" : baseUrl.toLowerCase(java.util.Locale.ROOT);
            if (host.contains("dashscope-intl.aliyuncs.com")) {
                return "https://dashscope-intl.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank";
            }
            return "https://dashscope.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank";
        }

        @Override
        public String modelTag() {
            return props.versionTag();
        }
    }
}
