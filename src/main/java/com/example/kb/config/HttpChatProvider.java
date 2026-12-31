package com.example.kb.config;

import com.example.kb.common.Json;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** OpenAI 兼容的对话补全客户端，kb.model.generation.provider 为 remote 时使用。 */
public class HttpChatProvider implements GenerationProvider {

    private final KbProperties.ModelProps props;
    private final HttpModelClient http;

    public HttpChatProvider(KbProperties.ModelProps props, HttpModelClient http) {
        this.props = props;
        this.http = http;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Output generate(Request request) {
        String url = props.getBaseUrl() + (props.getEndpoint() == null || props.getEndpoint().isBlank() ? "/chat/completions" : props.getEndpoint());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", props.getName());
        body.put("temperature", request.temperature());
        body.put("response_format", Map.of("type", "json_object"));
        body.put("messages", List.of(
                Map.of("role", "system", "content", request.systemPrompt()),
                Map.of("role", "user", "content", request.userPrompt())));
        Map<String, Object> resp = Json.toMap(http.postJson(url, props.getApiKey(), body, props.getTimeout()));
        String content = "";
        List<Object> choices = (List<Object>) resp.get("choices");
        if (choices != null && !choices.isEmpty()) {
            Map<String, Object> first = (Map<String, Object>) choices.get(0);
            Map<String, Object> message = (Map<String, Object>) first.get("message");
            content = String.valueOf(message.getOrDefault("content", ""));
        }
        int promptTokens = GenerationProvider.estimatePromptTokens(request);
        int completionTokens = 0;
        boolean usageSeen = false;
        Object usage = resp.get("usage");
        if (usage instanceof Map<?, ?> u) {
            Object pt = u.get("prompt_tokens");
            Object ct = u.get("completion_tokens");
            if (pt instanceof Number n) {
                promptTokens = n.intValue();
                usageSeen = true;
            }
            if (ct instanceof Number n) {
                completionTokens = n.intValue();
                usageSeen = true;
            }
        }
        boolean estimated = !usageSeen;
        if (completionTokens == 0) {
            completionTokens = com.example.kb.common.TextUtil.estimateTokens(content);
            estimated = true;
        }
        return new Output(content, promptTokens, completionTokens, props.versionTag(), estimated);
    }

    @Override
    public void stream(Request request, Consumer<String> onDelta, BooleanSupplier cancelled) {
        stream(request, onDelta, cancelled, output -> {
        });
    }

    @Override
    @SuppressWarnings("unchecked")
    public void stream(Request request, Consumer<String> onDelta, BooleanSupplier cancelled, Consumer<Output> onComplete) {
        String url = props.getBaseUrl() + (props.getEndpoint() == null || props.getEndpoint().isBlank() ? "/chat/completions" : props.getEndpoint());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", props.getName());
        body.put("temperature", request.temperature());
        body.put("response_format", Map.of("type", "json_object"));
        body.put("stream", true);
        body.put("stream_options", Map.of("include_usage", true));
        body.put("messages", List.of(
                Map.of("role", "system", "content", request.systemPrompt()),
                Map.of("role", "user", "content", request.userPrompt())));
        AtomicBoolean emitted = new AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicInteger usagePrompt = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicInteger usageCompletion = new java.util.concurrent.atomic.AtomicInteger(0);
        StringBuilder streamed = new StringBuilder();
        Duration timeout = props.getStreamTimeout() == null ? Duration.ofMinutes(5) : props.getStreamTimeout();
        try {
            http.postEventStream(url, props.getApiKey(), body, timeout, data -> {
                try {
                    Map<String, Object> chunk = Json.toMap(data);
                    if (chunk.get("usage") instanceof Map<?, ?> u) {
                        Object pt = u.get("prompt_tokens");
                        Object ct = u.get("completion_tokens");
                        if (pt instanceof Number n && n.intValue() > 0) {
                            usagePrompt.set(n.intValue());
                        }
                        if (ct instanceof Number n && n.intValue() > 0) {
                            usageCompletion.set(n.intValue());
                        }
                    }
                    List<Object> choices = (List<Object>) chunk.get("choices");
                    if (choices == null || choices.isEmpty()) {
                        return;
                    }
                    Map<String, Object> first = (Map<String, Object>) choices.get(0);
                    String content = null;
                    Object deltaObj = first.get("delta");
                    if (deltaObj instanceof Map<?, ?> dm) {
                        Object c = dm.get("content");
                        if (c instanceof String str) {
                            content = str;
                        }
                    }
                    if (content == null) {
                        Object msg = first.get("message");
                        if (msg instanceof Map<?, ?> mm && mm.get("content") instanceof String str) {
                            content = str;
                        }
                    }
                    if (content != null && !content.isEmpty()) {
                        emitted.set(true);
                        streamed.append(content);
                        onDelta.accept(content);
                    }
                } catch (Exception ignored) {
                    // 忽略格式不对或只有 usage 的 SSE 帧
                }
            }, cancelled);
        } catch (RuntimeException e) {
            if (emitted.get() || (cancelled != null && cancelled.getAsBoolean())) {
                throw e;
            }
            // 提供方或网络不支持 SSE 流式：退回同步调用，再按块推送原始 JSON。
            Output output = generate(request);
            GenerationProvider.emitInChunks(output.content(), onDelta, cancelled);
            onComplete.accept(output);
            return;
        }
        int promptTokens = usagePrompt.get() > 0 ? usagePrompt.get() : GenerationProvider.estimatePromptTokens(request);
        int completionTokens = usageCompletion.get() > 0 ? usageCompletion.get()
                : com.example.kb.common.TextUtil.estimateTokens(streamed.toString());
        boolean estimated = !(usagePrompt.get() > 0 && usageCompletion.get() > 0);
        onComplete.accept(new Output("", promptTokens, completionTokens, props.versionTag(), estimated));
    }
}
