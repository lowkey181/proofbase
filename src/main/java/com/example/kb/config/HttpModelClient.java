package com.example.kb.config;

import com.example.kb.common.Json;
import com.example.kb.common.Masking;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 最小的 OpenAI 兼容 HTTP 客户端，模型提供方配成远程时使用。 */
public final class HttpModelClient {

    private final HttpClient client;

    public HttpModelClient(Duration connectTimeout) {
        this.client = HttpClient.newBuilder().connectTimeout(connectTimeout == null ? Duration.ofSeconds(5) : connectTimeout).build();
    }

    public String postJson(String url, String apiKey, Map<String, Object> body, Duration timeout) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(timeout == null ? Duration.ofSeconds(30) : timeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(Json.toJson(body)));
            if (apiKey != null && !apiKey.isBlank()) {
                builder.header("Authorization", "Bearer " + apiKey);
            }
            HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("model endpoint returned HTTP " + response.statusCode() + ": " + Masking.mask(response.body()));
            }
            return response.body();
        } catch (IOException e) {
            throw new IllegalStateException("model endpoint IO error: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("model endpoint call interrupted");
        }
    }

    /**
     * 发起流式 POST 请求，收到每个 SSE {@code data:} 载荷后立刻交给 {@code onData}。
     * 非 2xx 响应或 IO 异常会抛 IllegalStateException，调用方可以退回 postJson。
     */
    public void postEventStream(String url, String apiKey, Map<String, Object> body, Duration timeout,
                                Consumer<String> onData, BooleanSupplier cancelled) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout == null ? Duration.ofSeconds(120) : timeout)
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(Json.toJson(body)));
        if (apiKey != null && !apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        try {
            HttpResponse<InputStream> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String errorBody;
                try (InputStream err = response.body()) {
                    errorBody = new String(err.readAllBytes(), StandardCharsets.UTF_8);
                }
                throw new IllegalStateException("model endpoint returned HTTP " + response.statusCode() + ": " + Masking.mask(errorBody));
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (cancelled != null && cancelled.getAsBoolean()) {
                        return;
                    }
                    if (line.isEmpty() || line.startsWith(":")) {
                        continue;
                    }
                    if (!line.startsWith("data:")) {
                        continue;
                    }
                    String data = line.substring(5).trim();
                    if (data.isEmpty()) {
                        continue;
                    }
                    if ("[DONE]".equals(data)) {
                        break;
                    }
                    onData.accept(data);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("model endpoint stream IO error: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("model endpoint stream interrupted");
        }
    }

    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> asList(Object value) {
        return value instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }
}
