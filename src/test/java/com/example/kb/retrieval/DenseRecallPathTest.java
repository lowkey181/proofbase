package com.example.kb.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.config.KbProperties;
import com.example.kb.index.vector.VectorIndex;
import com.example.kb.observability.MetricsService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;

class DenseRecallPathTest {

    private static final String VERSION = "qwen3.7-text-embedding@1";

    private static KbProperties props(boolean strict) {
        KbProperties.ModelProps embedding = new KbProperties.ModelProps();
        embedding.setProvider("http");
        embedding.setName("qwen3.7-text-embedding");
        embedding.setVersion("1");
        embedding.setDimensions(1024);
        KbProperties props = new KbProperties();
        props.setModel(Map.of("embedding", embedding));
        props.getRetrieval().setStrictModelCheck(strict);
        return props;
    }

    private static DenseRecallPath path(VectorIndex index, EmbeddingModel model, KbProperties props) {
        return new DenseRecallPath(index, model, props, mock(MetricsService.class));
    }

    @Test
    void degradesWithClearDimensionErrorBeforeCallingRemoteEmbedding() {
        VectorIndex index = mock(VectorIndex.class);
        EmbeddingModel model = mock(EmbeddingModel.class);
        when(index.embeddingVersions("kb", "snap")).thenReturn(Set.of(VERSION));
        when(index.embeddingDimensions("kb", "snap")).thenReturn(384);
        DenseRecallPath dense = path(index, model, props(false));

        assertThatThrownBy(() -> dense.recall("kb", "snap", "问题", List.of("u:alice"), Map.of(), 5))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("384")
                .hasMessageContaining("1024");
        verify(model, never()).embed(anyString());
    }

    @Test
    void strictModelCheckRejectsDimensionMismatchAsIndexModelMismatch() {
        VectorIndex index = mock(VectorIndex.class);
        EmbeddingModel model = mock(EmbeddingModel.class);
        when(index.embeddingVersions("kb", "snap")).thenReturn(Set.of(VERSION));
        when(index.embeddingDimensions("kb", "snap")).thenReturn(384);
        DenseRecallPath dense = path(index, model, props(true));

        assertThatThrownBy(() -> dense.recall("kb", "snap", "问题", List.of("u:alice"), Map.of(), 5))
                .isInstanceOfSatisfying(KbException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.INDEX_MODEL_MISMATCH);
                    assertThat(e.getMessage()).contains("384").contains("1024");
                });
        verify(model, never()).embed(anyString());
    }
}
