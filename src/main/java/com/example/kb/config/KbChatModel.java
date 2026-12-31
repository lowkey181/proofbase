package com.example.kb.config;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

/**
 * 基于所配置生成提供方的 Spring AI ChatModel 适配器，带 E-09 治理。
 * 同步回答经 ChatClient（advisor 链）调用，SSE 走 stream(Prompt)。
 */
public class KbChatModel implements ChatModel {

    private final GenerationProvider provider;
    private final KbProperties.ModelProps props;
    private final ResilientCaller caller;
    private final com.example.kb.observability.MetricsService metrics;
    private final String kind;
    private final Map<String, GenerationProvider.Output> usageByTrace = new ConcurrentHashMap<>();

    public KbChatModel(GenerationProvider provider, KbProperties.ModelProps props, ResilientCaller caller,
                       com.example.kb.observability.MetricsService metrics) {
        this(provider, props, caller, metrics, "generation");
    }

    public KbChatModel(GenerationProvider provider, KbProperties.ModelProps props, ResilientCaller caller,
                       com.example.kb.observability.MetricsService metrics, String kind) {
        this.provider = provider;
        this.props = props;
        this.caller = caller;
        this.metrics = metrics;
        this.kind = kind == null || kind.isBlank() ? "generation" : kind;
    }

    public String modelTag() {
        return props.versionTag();
    }

    public KbProperties.ModelProps props() {
        return props;
    }

    public GenerationProvider provider() {
        return provider;
    }

    /** 当前 trace 最近一次调用/流式响应中提供方上报的用量（拿不到时为 null）。 */
    public GenerationProvider.Output takeUsage(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            return null;
        }
        return usageByTrace.remove(traceId);
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        GenerationProvider.Request req = toRequest(prompt);
        long start = System.nanoTime();
        GenerationProvider.Output output;
        try {
            output = caller.call(kind, () -> provider.generate(req));
        } catch (RuntimeException e) {
            if (metrics != null) {
                int estPrompt = com.example.kb.common.TextUtil.estimateTokens(req.systemPrompt())
                        + com.example.kb.common.TextUtil.estimateTokens(req.userPrompt());
                metrics.recordModelCall(kind, modelTag(), false, Duration.ofNanos(System.nanoTime() - start),
                        estPrompt, 0, 0.0);
            }
            throw e;
        }
        rememberUsage(output);
        long nanos = System.nanoTime() - start;
        if (metrics != null) {
            double cost = output.promptTokens() / 1000.0 * props.getPriceInputPer1k()
                    + output.completionTokens() / 1000.0 * props.getPriceOutputPer1k();
            metrics.recordModelCall(kind, modelTag(), true, Duration.ofNanos(nanos), output.promptTokens(),
                    output.completionTokens(), cost);
        }
        return new ChatResponse(List.of(new Generation(new AssistantMessage(output.content()))));
    }

    private void rememberUsage(GenerationProvider.Output output) {
        if (output == null) {
            return;
        }
        String traceId = com.example.kb.common.TraceContext.traceId();
        if (traceId != null && !traceId.isBlank()) {
            usageByTrace.put(traceId, output);
        }
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        GenerationProvider.Request req = toRequest(prompt);
        String traceId = com.example.kb.common.TraceContext.traceId();
        return Flux.create(sink -> {
            AtomicBoolean cancelled = new AtomicBoolean(false);
            AtomicLong firstDelta = new AtomicLong(0);
            sink.onCancel(() -> cancelled.set(true));
            Thread.ofVirtual().name("kb-chat-stream").start(() -> {
                long start = System.nanoTime();
                try {
                    // 流式响应从不重试，也不包整条流的超时（delta 可能已经发出去了）；
                    // HTTP 流超时由提供方按 kb.model.generation.stream-timeout 控制。
                    caller.runStream(kind, () -> provider.stream(req, delta -> {
                        if (cancelled.get()) {
                            return;
                        }
                        firstDelta.compareAndSet(0, System.nanoTime() - start);
                        sink.next(new ChatResponse(List.of(new Generation(new AssistantMessage(delta)))));
                    }, cancelled::get, output -> {
                        if (output != null) {
                            if (traceId != null && !traceId.isBlank()) {
                                usageByTrace.put(traceId, output);
                            }
                            if (metrics != null) {
                                double cost = output.promptTokens() / 1000.0 * props.getPriceInputPer1k()
                                        + output.completionTokens() / 1000.0 * props.getPriceOutputPer1k();
                                metrics.recordModelCall(kind, modelTag(), true,
                                        Duration.ofNanos(System.nanoTime() - start), output.promptTokens(),
                                        output.completionTokens(), cost);
                            }
                        }
                    }));
                    if (!cancelled.get()) {
                        sink.complete();
                    }
                } catch (Throwable t) {
                    if (!cancelled.get()) {
                        sink.error(t);
                    }
                }
            });
        });
    }

    static GenerationProvider.Request toRequest(Prompt prompt) {
        String system = "";
        String user = "";
        if (prompt != null) {
            SystemMessage sm = prompt.getSystemMessage();
            if (sm != null && sm.getText() != null) {
                system = sm.getText();
            }
            UserMessage um = prompt.getUserMessage();
            if (um != null && um.getText() != null) {
                user = um.getText();
            }
            if (user.isEmpty()) {
                List<Message> messages = prompt.getInstructions();
                if (messages != null) {
                    StringBuilder sb = new StringBuilder();
                    for (Message m : messages) {
                        if (m instanceof UserMessage u) {
                            sb.append(u.getText());
                        } else if (m instanceof SystemMessage s && system.isEmpty()) {
                            system = s.getText();
                        }
                    }
                    user = sb.toString();
                }
            }
        }
        return new GenerationProvider.Request(system, user, 0.1);
    }
}
