package com.example.kb.config;

import com.example.kb.common.TextUtil;
import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;

/**
 * 确定性的本地 embedding 模型，kb.model.embedding.provider=local（离线默认）时使用。
 * 对词项（中文二元组 + 英文单词）做特征哈希，映射成固定维度、L2 归一化的向量。
 * 它是真正的 EmbeddingModel 实现，所以流水线其余部分与提供方无关。
 */
public class LocalHashEmbeddingModel implements EmbeddingModel {

    private final int dimensions;
    private final String modelName;

    public LocalHashEmbeddingModel(int dimensions, String modelName) {
        this.dimensions = dimensions;
        this.modelName = modelName;
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<String> inputs = request.getInstructions();
        List<Embedding> embeddings = new ArrayList<>();
        for (int i = 0; i < inputs.size(); i++) {
            embeddings.add(new Embedding(embedText(inputs.get(i)), i));
        }
        EmbeddingResponseMetadata metadata = new EmbeddingResponseMetadata();
        metadata.setModel(modelName);
        return new EmbeddingResponse(embeddings, metadata);
    }

    @Override
    public float[] embed(Document document) {
        return embedText(document.getText());
    }

    @Override
    public float[] embed(String text) {
        return embedText(text);
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        List<float[]> out = new ArrayList<>(texts.size());
        for (String t : texts) {
            out.add(embedText(t));
        }
        return out;
    }

    @Override
    public int dimensions() {
        return dimensions;
    }

    public float[] embedText(String text) {
        float[] vec = new float[dimensions];
        if (text == null || text.isBlank()) {
            return vec;
        }
        List<String> terms = TextUtil.terms(text);
        // 中文短查询再补上单字 unigram
        for (String term : terms) {
            int h = fnv(term);
            int idx = Math.floorMod(h, dimensions);
            float sign = ((h >>> 31) & 1) == 0 ? 1f : -1f;
            vec[idx] += sign;
        }
        String norm = TextUtil.normalizeLower(text);
        for (int i = 0; i < norm.length(); i++) {
            char c = norm.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fff') {
                int h = fnv(String.valueOf(c));
                int idx = Math.floorMod(h, dimensions);
                vec[idx] += 0.35f;
            }
        }
        double n = 0;
        for (float v : vec) {
            n += v * v;
        }
        n = Math.sqrt(n);
        if (n > 0) {
            for (int i = 0; i < vec.length; i++) {
                vec[i] = (float) (vec[i] / n);
            }
        }
        return vec;
    }

    private static int fnv(String s) {
        int h = 0x811c9dc5;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= 0x01000193;
        }
        return h;
    }
}
