package com.example.kb.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.kb.observability.MetricsService;
import io.micrometer.core.instrument.Counter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

class GovernedEmbeddingModelBatchTest {

    private static MetricsService metrics() {
        MetricsService metrics = mock(MetricsService.class);
        when(metrics.counter(anyString(), any(String[].class))).thenReturn(mock(Counter.class));
        return metrics;
    }

    @Test
    void defaultsToTwentyInputsPerBatchForRemoteCompatibility() {
        KbProperties.ModelProps embedding = new KbProperties.ModelProps();
        assertThat(embedding.getBatchSize()).isEqualTo(20);
        embedding.setKind("embedding");
        KbProperties props = new KbProperties();
        props.setModel(Map.of("embedding", embedding));

        EmbeddingModel delegate = mock(EmbeddingModel.class);
        List<Integer> batchSizes = new ArrayList<>();
        when(delegate.embed(anyList())).thenAnswer(inv -> {
            List<String> batch = inv.getArgument(0);
            batchSizes.add(batch.size());
            List<float[]> vectors = new ArrayList<>();
            for (int i = 0; i < batch.size(); i++) {
                vectors.add(new float[]{1f, 2f, 3f});
            }
            return vectors;
        });
        GovernedEmbeddingModel model = new GovernedEmbeddingModel(delegate, embedding,
                new ResilientCaller(props), metrics());
        List<String> inputs = new ArrayList<>();
        for (int i = 0; i < 45; i++) {
            inputs.add("chunk-" + i);
        }
        EmbeddingResponse response = model.call(new EmbeddingRequest(inputs, null));
        assertThat(batchSizes).containsExactly(20, 20, 5);
        assertThat(response.getResults()).hasSize(45);
    }
}
