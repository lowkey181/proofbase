package com.example.kb.chunk;

import com.example.kb.config.KbProperties;

/** 一次构建生效的分块参数；任一项变化都会改变 strategy_version（C-02、C-08）。 */
public record ChunkParams(String strategy, int windowTokens, double overlapRatio, int maxTokens,
                          boolean parentChildEnabled, double semanticThreshold, int minChars) {

    public static ChunkParams from(KbProperties.Chunk c, String strategy, java.util.Map<String, Object> override) {
        int window = override != null && override.get("windowTokens") instanceof Number n ? n.intValue() : c.getWindowTokens();
        double overlap = override != null && override.get("overlapRatio") instanceof Number n ? n.doubleValue() : c.getOverlapRatio();
        int maxTokens = override != null && override.get("maxTokens") instanceof Number n ? n.intValue() : c.getMaxTokens();
        boolean parentChild = override != null && override.get("parentChildEnabled") instanceof Boolean b ? b : c.isParentChildEnabled();
        double semantic = override != null && override.get("semanticThreshold") instanceof Number n ? n.doubleValue() : c.getSemanticThreshold();
        int minChars = override != null && override.get("minChars") instanceof Number n ? n.intValue() : c.getMinChars();
        return new ChunkParams(strategy, window, overlap, maxTokens, parentChild, semantic, minChars);
    }

    public String canonical() {
        return strategy + "|w=" + windowTokens + "|o=" + overlapRatio + "|m=" + maxTokens + "|p=" + parentChildEnabled
                + "|s=" + semanticThreshold + "|min=" + minChars;
    }
}
