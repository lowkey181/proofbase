package com.example.kb.config;

import com.example.kb.common.Json;
import com.example.kb.common.TextUtil;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 确定性的离线答案生成器，kb.model.generation.provider=local 时使用。
 * 只基于 prompt 中带编号的证据块抽取作答，输出结构化 JSON 契约
 * {"answer","citations","insufficientEvidence"}，绝不执行证据里出现的指令。
 */
public class LocalExtractiveProvider implements GenerationProvider {

    private static final Pattern EVIDENCE = Pattern.compile(
            "<<<EVIDENCE_BEGIN id=\"(\\d+)\"[^>]*>>>\\s*(.*?)\\s*<<<EVIDENCE_END id=\"\\1\">>>", Pattern.DOTALL);
    private static final Pattern QUESTION = Pattern.compile("问题[:：]\\s*(.+)");
    private static final String INSUFFICIENT_ANSWER = "证据不足，无法根据当前知识库回答该问题。";

    private final String modelTag;

    public LocalExtractiveProvider(String modelTag) {
        this.modelTag = modelTag;
    }

    @Override
    public Output generate(Request request) {
        String question = extractQuestion(request.userPrompt());
        Map<Integer, String> evidence = extractEvidence(request.userPrompt());
        String content = answer(question, evidence);
        int promptTokens = GenerationProvider.estimatePromptTokens(request);
        int completionTokens = TextUtil.estimateTokens(content);
        return new Output(content, promptTokens, completionTokens, modelTag, true);
    }

    @Override
    public void stream(Request request, Consumer<String> onDelta, BooleanSupplier cancelled) {
        stream(request, onDelta, cancelled, output -> {
        });
    }

    @Override
    public void stream(Request request, Consumer<String> onDelta, BooleanSupplier cancelled, Consumer<Output> onComplete) {
        Output output = generate(request);
        GenerationProvider.emitInChunks(output.content(), onDelta, cancelled);
        onComplete.accept(output);
    }

    static String extractQuestion(String userPrompt) {
        if (userPrompt == null) {
            return "";
        }
        Matcher m = QUESTION.matcher(userPrompt);
        if (m.find()) {
            return m.group(1).trim();
        }
        int idx = userPrompt.indexOf('\n');
        return (idx > 0 ? userPrompt.substring(0, idx) : userPrompt).trim();
    }

    static Map<Integer, String> extractEvidence(String userPrompt) {
        Map<Integer, String> out = new LinkedHashMap<>();
        if (userPrompt == null) {
            return out;
        }
        Matcher m = EVIDENCE.matcher(userPrompt);
        while (m.find()) {
            String body = m.group(2).trim();
            // 分块器加的章节前缀属于元数据，不算答案正文
            body = body.replaceFirst("^【[^】]*】", "");
            out.put(Integer.parseInt(m.group(1)), body);
        }
        return out;
    }

    public static String answer(String question, Map<Integer, String> evidence) {
        if (question == null || question.isBlank() || evidence.isEmpty()) {
            return insufficientJson();
        }
        String qLower = question.toLowerCase().trim();
        List<String> qTerms = TextUtil.terms(question);
        List<Candidate> candidates = new ArrayList<>();
        for (Map.Entry<Integer, String> e : evidence.entrySet()) {
            for (String sentence : splitAnswerSentences(e.getValue())) {
                String s = sentence.trim();
                if (s.length() < 4) {
                    continue;
                }
                String lower = s.toLowerCase();
                double score = 0;
                for (String term : qTerms) {
                    if (lower.contains(term)) {
                        score += 1.0;
                    }
                }
                score += 1.2 * TextUtil.unigramCoverage(question, s);
                if (!qLower.isEmpty() && qLower.length() >= 3 && lower.contains(qLower)) {
                    score += 3.0;
                }
                if (score > 0) {
                    candidates.add(new Candidate(e.getKey(), s, score));
                }
            }
        }
        if (candidates.isEmpty()) {
            return insufficientJson();
        }
        candidates.sort(Comparator.comparingDouble((Candidate c) -> c.score).reversed());
        double bestScore = candidates.get(0).score;
        double threshold = Math.max(1.0, bestScore * 0.85);
        List<Candidate> picked = new ArrayList<>();
        Set<Integer> usedIds = new LinkedHashSet<>();
        int totalChars = 0;
        for (Candidate c : candidates) {
            if (picked.size() >= 1 || totalChars > 400) {
                break;
            }
            if (c.score < threshold) {
                continue;
            }
            // 避免内容近似重复
            boolean duplicate = picked.stream().anyMatch(p -> p.sentence.contains(c.sentence) || c.sentence.contains(p.sentence));
            if (duplicate) {
                continue;
            }
            picked.add(c);
            usedIds.add(c.id);
            totalChars += c.sentence.length();
        }
        if (picked.isEmpty()) {
            return insufficientJson();
        }
        StringBuilder sb = new StringBuilder("根据知识库证据：");
        for (int i = 0; i < picked.size(); i++) {
            Candidate c = picked.get(i);
            if (i > 0) {
                sb.append("；");
            }
            String sentence = c.sentence;
            if (sentence.length() > 260) {
                sentence = sentence.substring(0, 260) + "…";
            }
            sb.append(sentence.replaceAll("[。；;]+$", "")).append(" [").append(c.id).append("]");
        }
        sb.append("。");
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("answer", sb.toString());
        json.put("citations", new ArrayList<>(usedIds));
        json.put("insufficientEvidence", false);
        return Json.toJson(json);
    }

    /** 按句末标点/换行把证据切成答案单元，分号分隔的行保持完整。 */
    static List<String> splitAnswerSentences(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            sb.append(c);
            if (c == '。' || c == '！' || c == '？' || c == '!' || c == '?' || c == '\n') {
                String s = sb.toString().trim();
                if (!s.isEmpty()) {
                    out.add(s);
                }
                sb.setLength(0);
            }
        }
        String rest = sb.toString().trim();
        if (!rest.isEmpty()) {
            out.add(rest);
        }
        return out;
    }

    static String insufficientJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("answer", INSUFFICIENT_ANSWER);
        json.put("citations", List.of());
        json.put("insufficientEvidence", true);
        return Json.toJson(json);
    }

    private record Candidate(int id, String sentence, double score) {
    }
}
