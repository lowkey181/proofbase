package com.example.kb.chunk;

import com.example.kb.common.TextUtil;
import java.util.ArrayList;
import java.util.List;

/** 带重叠的窗口切分公共方法，供内置策略复用。 */
public final class TextWindowSplitter {

    private TextWindowSplitter() {
    }

    public static List<String> windows(String text, int windowTokens, double overlapRatio, int maxTokens) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        int window = Math.max(16, windowTokens);
        int overlapTokens = (int) Math.round(window * Math.max(0.0, Math.min(0.9, overlapRatio)));
        List<String> sentences = TextUtil.splitSentences(text);
        if (sentences.isEmpty()) {
            sentences = List.of(text);
        }
        List<String> buffer = new ArrayList<>();
        int bufferTokens = 0;
        for (String sentence : sentences) {
            int st = TextUtil.estimateTokens(sentence);
            if (st > maxTokens) {
                if (!buffer.isEmpty()) {
                    out.add(String.join(" ", buffer));
                    buffer.clear();
                    bufferTokens = 0;
                }
                for (String piece : hardSplit(sentence, maxTokens)) {
                    out.add(piece);
                }
                continue;
            }
            if (bufferTokens + st > window && !buffer.isEmpty()) {
                out.add(String.join(" ", buffer));
                List<String> tail = new ArrayList<>();
                int tailTokens = 0;
                for (int i = buffer.size() - 1; i >= 0; i--) {
                    int t = TextUtil.estimateTokens(buffer.get(i));
                    if (tailTokens + t > overlapTokens) {
                        break;
                    }
                    tail.add(0, buffer.get(i));
                    tailTokens += t;
                }
                buffer = tail;
                bufferTokens = tailTokens;
            }
            buffer.add(sentence);
            bufferTokens += st;
        }
        if (!buffer.isEmpty()) {
            out.add(String.join(" ", buffer));
        }
        return out;
    }

    public static List<String> hardSplit(String text, int maxTokens) {
        List<String> out = new ArrayList<>();
        int maxChars = Math.max(16, maxTokens);
        int i = 0;
        while (i < text.length()) {
            int end = Math.min(text.length(), i + maxChars);
            out.add(text.substring(i, end));
            i = end;
        }
        return out;
    }

    public static String withPrefix(String sectionPath, String content) {
        if (sectionPath == null || sectionPath.isBlank()) {
            return content;
        }
        return "【" + sectionPath + "】" + content;
    }

    public static ChunkDraft draft(int ordinal, String content, String sectionPath, Integer pageNo, Integer parentOrdinal) {
        String trimmed = content == null ? "" : content.trim();
        return new ChunkDraft(ordinal, trimmed, sectionPath, pageNo, parentOrdinal, TextUtil.estimateTokens(trimmed));
    }
}
