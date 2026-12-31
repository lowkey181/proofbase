package com.example.kb.config;

import com.example.kb.common.TextUtil;
import com.example.kb.observability.MetricsService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;

/**
 * 带 E-09 治理的 Spring AI EmbeddingModel 装饰器：按批次调用，带超时/重试/熔断，
 * 并记录调用、批次、token、费用的指标。每个 embedding 批次单独重试。
 */
public class GovernedEmbeddingModel implements EmbeddingModel {

    private final EmbeddingModel delegate;
    private final KbProperties.ModelProps props;
    private final ResilientCaller caller;
    private final MetricsService metrics;

    public GovernedEmbeddingModel(EmbeddingModel delegate, KbProperties.ModelProps props, ResilientCaller caller,
                                  MetricsService metrics) {
        this.delegate = delegate;
        this.props = props;
        this.caller = caller;
        this.metrics = metrics;
    }

    public String modelTag() {
        return props.versionTag();
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<String> inputs = request.getInstructions();
        List<Embedding> all = new ArrayList<>();
        int batchSize = Math.max(1, props.getBatchSize());
        for (int from = 0; from < inputs.size(); from += batchSize) {
            int to = Math.min(inputs.size(), from + batchSize);
            List<String> batch = inputs.subList(from, to);
            long start = System.nanoTime();
            int tokens = batch.stream().mapToInt(TextUtil::estimateTokens).sum();
            double cost = tokens / 1000.0 * props.getPriceInputPer1k();
            List<float[]> vectors;
            try {
                vectors = caller.call("embedding", () -> delegate.embed(batch));
            } catch (RuntimeException e) {
                Duration failLatency = Duration.ofNanos(System.nanoTime() - start);
                if (metrics != null) {
                    metrics.recordModelCall("embedding", modelTag(), false, failLatency, tokens, 0, 0.0);
                }
                throw e;
            }
            Duration latency = Duration.ofNanos(System.nanoTime() - start);
            if (metrics != null) {
                metrics.counter(MetricsService.EMBEDDING_CALLS, "model", modelTag()).increment(batch.size());
                metrics.counter(MetricsService.EMBEDDING_BATCHES, "model", modelTag()).increment();
                metrics.recordModelCall("embedding", modelTag(), true, latency, tokens, 0, cost);
            }
            for (int i = 0; i < vectors.size(); i++) {
                all.add(new Embedding(vectors.get(i), from + i));
            }
        }
        EmbeddingResponseMetadata metadata = new EmbeddingResponseMetadata();
        metadata.setModel(modelTag());
        return new EmbeddingResponse(all, metadata);
    }

    @Override
    public float[] embed(Document document) {
        return embed(document.getText());
    }

    @Override
    public float[] embed(String text) {
        return embed(List.of(text)).get(0);
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        EmbeddingResponse response = call(new EmbeddingRequest(texts, null));
        List<float[]> out = new ArrayList<>();
        for (Embedding e : response.getResults()) {
            out.add(e.getOutput());
        }
        return out;
    }

    @Override
    public int dimensions() {
        return props.getDimensions() > 0 ? props.getDimensions() : delegate.dimensions();
    }
}
