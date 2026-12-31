package com.example.kb.chunk;

import com.example.kb.common.TextUtil;
import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Component;

/** 语义切分：句子组与当前质心的余弦相似度低于阈值时就切断。 */
@Component
public class SemanticStrategy implements ChunkStrategy {

    public static final String NAME = "SEMANTIC";
    private final EmbeddingModel embeddingModel;

    public SemanticStrategy(EmbeddingModel embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<ChunkDraft> chunk(ParsedDocument document, ChunkParams params) {
        List<ChunkDraft> drafts = new ArrayList<>();
        int ordinal = 0;
        for (ParsedBlock block : normalizeBlocks(document.blocks())) {
            List<String> sentences = TextUtil.splitSentences(block.content());
            if (sentences.isEmpty()) {
                continue;
            }
            List<String> groups = new ArrayList<>();
            List<String> current = new ArrayList<>();
            float[] centroid = null;
            int currentTokens = 0;
            for (String sentence : sentences) {
                if (TextUtil.estimateTokens(sentence) > params.maxTokens()) {
                    for (String piece : TextWindowSplitter.hardSplit(sentence, params.maxTokens())) {
                        groups.add(piece);
                    }
                    continue;
                }
                float[] vec = embeddingModel.embed(sentence);
                if (current.isEmpty()) {
                    current.add(sentence);
                    centroid = vec.clone();
                    currentTokens = TextUtil.estimateTokens(sentence);
                    continue;
                }
                double sim = cosine(centroid, vec);
                boolean overflow = currentTokens + TextUtil.estimateTokens(sentence) > params.windowTokens();
                if (sim < params.semanticThreshold() || overflow) {
                    groups.add(String.join(" ", current));
                    current = new ArrayList<>();
                    current.add(sentence);
                    centroid = vec.clone();
                    currentTokens = TextUtil.estimateTokens(sentence);
                } else {
                    current.add(sentence);
                    currentTokens += TextUtil.estimateTokens(sentence);
                    centroid = normalize(add(centroid, vec));
                }
            }
            if (!current.isEmpty()) {
                groups.add(String.join(" ", current));
            }
            for (String g : attachDangling(groups, params.maxTokens())) {
                drafts.add(TextWindowSplitter.draft(ordinal++, TextWindowSplitter.withPrefix(block.sectionPath(), g),
                        block.sectionPath(), block.pageNo(), null));
            }
        }
        return drafts;
    }

    /** 分块校验：以逗号/冒号类符号结尾，或以标点开头的分块会被拒绝。 */
    private static final java.util.Set<String> DANGLING_ENDINGS = java.util.Set.of(
            ",", "，", "、", "和", "及", "以及", "或者", "或", "但是", "但", "并且", "而", "与", ":", "：");
    private static final java.util.Set<String> DANGLING_STARTS = java.util.Set.of(
            "。", "，", ",", "、", "）", ")", "；", ";", "：", ":");

    /**
     * 把以逗号/冒号结尾的悬空块合并到同一章节的下一个块。
     * 这也能修复解析器归一化之前入库的 revision，
     * 已 PARSED 的 revision 重试时不用重新上传文档就能受益。
     */
    static List<ParsedBlock> normalizeBlocks(List<ParsedBlock> blocks) {
        List<ParsedBlock> out = new ArrayList<>();
        if (blocks == null) {
            return out;
        }
        for (int i = 0; i < blocks.size(); i++) {
            ParsedBlock current = blocks.get(i);
            while (endsDangling(current.content()) && i + 1 < blocks.size()
                    && java.util.Objects.equals(current.sectionPath(), blocks.get(i + 1).sectionPath())) {
                ParsedBlock next = blocks.get(i + 1);
                String joined = current.content().trim() + " " + next.content().trim();
                current = new ParsedBlock(current.sectionPath(), current.pageNo(), joined);
                i++;
            }
            out.add(current);
        }
        return out;
    }

    private static boolean endsDangling(String content) {
        if (content == null) {
            return false;
        }
        String c = content.trim();
        return !c.isEmpty() && DANGLING_ENDINGS.contains(c.substring(c.length() - 1));
    }

    /**
     * C-06：语义边界可能正好落在引导语（"...："）后面，或落在一行表达式代码中间（"foo,"）。
     * 把这类碎片并入下一组（若是末尾则挂到上一组），避免截断产物触发分块校验；
     * 合并后若超出 maxTokens，则保留碎片原样，由校验决定是否转人工审核。
     */
    static List<String> attachDangling(List<String> groups, int maxTokens) {
        List<String> out = new ArrayList<>();
        String carry = null;
        for (String g : groups) {
            String candidate = carry == null ? g : carry + " " + g;
            carry = null;
            if (isDangling(candidate)) {
                carry = candidate;
                continue;
            }
            out.add(candidate);
        }
        if (carry != null) {
            if (!out.isEmpty()) {
                String last = out.get(out.size() - 1);
                String merged = last + " " + carry;
                if (TextUtil.estimateTokens(merged) <= maxTokens) {
                    out.set(out.size() - 1, merged);
                } else if (TextUtil.estimateTokens(carry) <= maxTokens) {
                    out.add(carry);
                } else {
                    out.add(carry);
                }
            } else {
                out.add(carry);
            }
        }
        return out;
    }

    private static boolean isDangling(String content) {
        if (content == null) {
            return false;
        }
        String c = content.trim();
        if (c.isEmpty()) {
            return true;
        }
        String first = c.substring(0, 1);
        String last = c.substring(c.length() - 1);
        return DANGLING_ENDINGS.contains(last) || DANGLING_STARTS.contains(first);
    }

    private static double cosine(float[] a, float[] b) {
        if (a == null || b == null) {
            return 0;
        }
        double dot = 0;
        double na = 0;
        double nb = 0;
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        if (na == 0 || nb == 0) {
            return 0;
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }

    private static float[] add(float[] a, float[] b) {
        int n = Math.min(a.length, b.length);
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            out[i] = a[i] + b[i];
        }
        return out;
    }

    private static float[] normalize(float[] v) {
        double n = 0;
        for (float x : v) {
            n += x * x;
        }
        n = Math.sqrt(n);
        if (n == 0) {
            return v;
        }
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) {
            out[i] = (float) (v[i] / n);
        }
        return out;
    }
}
