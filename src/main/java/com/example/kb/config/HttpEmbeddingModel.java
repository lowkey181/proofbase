package com.example.kb.config;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.Json;
import com.example.kb.common.KbException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;

/** OpenAI 兼容的 embedding 接口（kb.model.embedding.provider 不是 local 时使用）。 */
public class HttpEmbeddingModel implements EmbeddingModel {

    private final KbProperties.ModelProps props;
    private final HttpModelClient http;

    public HttpEmbeddingModel(KbProperties.ModelProps props, HttpModelClient http) {
        this.props = props;
        this.http = http;
    }

    @Override
    @SuppressWarnings("unchecked")
    public EmbeddingResponse call(EmbeddingRequest request) {
        String url = props.getBaseUrl() + (props.getEndpoint() == null || props.getEndpoint().isBlank() ? "/embeddings" : props.getEndpoint());
        Map<String, Object> body = Map.of("model", props.getName(), "input", request.getInstructions());
        Map<String, Object> resp = Json.toMap(http.postJson(url, props.getApiKey(), body, props.getTimeout()));
        List<Embedding> embeddings = new ArrayList<>();
        Object data = resp.get("data");
        if (data instanceof List<?> list) {
            for (Object o : list) {
                Map<String, Object> item = (Map<String, Object>) o;
                List<Object> raw = (List<Object>) item.get("embedding");
                if (props.getDimensions() > 0 && raw.size() != props.getDimensions()) {
                    throw new KbException(ErrorCode.MODEL_UNAVAILABLE,
                            "Embedding 维度不匹配：KB_EMB_DIMENSIONS=" + props.getDimensions()
                                    + "，模型返回 " + raw.size() + " 维；请按模型实际维度修改配置并重建索引");
                }
                float[] vec = new float[raw.size()];
                for (int i = 0; i < raw.size(); i++) {
                    vec[i] = ((Number) raw.get(i)).floatValue();
                }
                int index = item.get("index") instanceof Number n ? n.intValue() : embeddings.size();
                embeddings.add(new Embedding(vec, index));
            }
        }
        EmbeddingResponseMetadata metadata = new EmbeddingResponseMetadata();
        metadata.setModel(props.versionTag());
        return new EmbeddingResponse(embeddings, metadata);
    }

    @Override
    public float[] embed(Document document) {
        return embed(document.getText());
    }

    @Override
    public float[] embed(String text) {
        return call(new EmbeddingRequest(List.of(text), null)).getResult().getOutput();
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        List<float[]> out = new ArrayList<>();
        for (Embedding e : call(new EmbeddingRequest(texts, null)).getResults()) {
            out.add(e.getOutput());
        }
        return out;
    }

    @Override
    public int dimensions() {
        return props.getDimensions();
    }
}
