package com.example.kb.config;

import com.example.kb.common.TextUtil;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Spring AI ChatModel 适配器底层的生成提供方。 */
public interface GenerationProvider {

    record Request(String systemPrompt, String userPrompt, double temperature) {
    }

    record Output(String content, int promptTokens, int completionTokens, String modelTag, boolean estimated) {
        public Output(String content, int promptTokens, int completionTokens, String modelTag) {
            this(content, promptTokens, completionTokens, modelTag, false);
        }
    }

    Output generate(Request request);

    void stream(Request request, Consumer<String> onDelta, BooleanSupplier cancelled);

    /** 流式变体，流结束后上报提供方返回的用量（没有时给出估算值）。 */
    default void stream(Request request, Consumer<String> onDelta, BooleanSupplier cancelled, Consumer<Output> onComplete) {
        stream(request, onDelta, cancelled);
        onComplete.accept(null);
    }

    static void emitInChunks(String content, Consumer<String> onDelta, BooleanSupplier cancelled) {
        int step = 12;
        for (int i = 0; i < content.length(); i += step) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                return;
            }
            onDelta.accept(content.substring(i, Math.min(content.length(), i + step)));
        }
    }

    static int estimatePromptTokens(Request request) {
        return TextUtil.estimateTokens(request.systemPrompt()) + TextUtil.estimateTokens(request.userPrompt());
    }
}
