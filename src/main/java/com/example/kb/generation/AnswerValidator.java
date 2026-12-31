package com.example.kb.generation;

import com.example.kb.common.Json;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** A-03 结构化答案 JSON 的格式校验；不合法时抛 FormatInvalidException。 */
@Component
public class AnswerValidator {

    public static class FormatInvalidException extends RuntimeException {
        public FormatInvalidException(String message) {
            super(message);
        }
    }

    public StructuredAnswer parse(String content, int availableCitations) {
        if (content == null || content.isBlank()) {
            throw new FormatInvalidException("empty generation output");
        }
        String trimmed = content.trim();
        if (trimmed.startsWith("```")) {
            int firstLine = trimmed.indexOf('\n');
            int lastFence = trimmed.lastIndexOf("```");
            if (firstLine > 0 && lastFence > firstLine) {
                trimmed = trimmed.substring(firstLine + 1, lastFence).trim();
            }
        }
        int start = trimmed.indexOf('{');
        int end = trimmed.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new FormatInvalidException("output is not a JSON object");
        }
        Map<String, Object> map;
        try {
            map = Json.toMap(trimmed.substring(start, end + 1));
        } catch (Exception e) {
            throw new FormatInvalidException("invalid JSON: " + e.getMessage());
        }
        Object answer = map.get("answer");
        Object citationsObj = map.get("citations");
        Object insufficient = map.get("insufficientEvidence");
        if (!(answer instanceof String answerText) || answerText.isBlank()) {
            throw new FormatInvalidException("missing or blank field: answer");
        }
        if (!(citationsObj instanceof List<?> list)) {
            throw new FormatInvalidException("missing or invalid field: citations");
        }
        if (!(insufficient instanceof Boolean insufficientFlag)) {
            throw new FormatInvalidException("missing or invalid field: insufficientEvidence");
        }
        List<Integer> citations = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Number n)) {
                throw new FormatInvalidException("citation index must be a number");
            }
            int idx = n.intValue();
            if (idx < 1 || idx > availableCitations) {
                throw new FormatInvalidException("citation index out of range: " + idx);
            }
            if (!citations.contains(idx)) {
                citations.add(idx);
            }
        }
        if (!insufficientFlag && citations.isEmpty()) {
            throw new FormatInvalidException("citations cannot be empty when insufficientEvidence is false");
        }
        return new StructuredAnswer(answerText.trim(), citations, insufficientFlag);
    }
}
