package com.example.kb.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.kb.config.KbProperties;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.Snapshot;
import com.example.kb.index.lexical.LexicalIndex;
import com.example.kb.index.vector.VectorIndex;
import com.example.kb.observability.MetricsService;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SnapshotIndexerDimensionGuardTest {

    private static SnapshotIndexer indexer(VectorIndex vectorIndex, BuildRepository builds, CatalogRepository catalog,
                                           ContentRepository content, LexicalIndex lexicalIndex) {
        KbProperties.ModelProps embedding = new KbProperties.ModelProps();
        embedding.setKind("embedding");
        embedding.setDimensions(1024);
        KbProperties props = new KbProperties();
        props.setModel(Map.of("embedding", embedding));
        return new SnapshotIndexer(builds, catalog, content, vectorIndex, lexicalIndex, props, mock(MetricsService.class));
    }

    @Test
    void vectorDimensionsCompatibleOnlyAcceptsMissingOrConfiguredDimension() {
        VectorIndex vectorIndex = mock(VectorIndex.class);
        when(vectorIndex.embeddingDimensions("kb", "old")).thenReturn(384);
        when(vectorIndex.embeddingDimensions("kb", "current")).thenReturn(1024);
        when(vectorIndex.embeddingDimensions("kb", "missing")).thenReturn(null);
        SnapshotIndexer indexer = indexer(vectorIndex, mock(BuildRepository.class), mock(CatalogRepository.class),
                mock(ContentRepository.class), mock(LexicalIndex.class));

        assertThat(indexer.vectorDimensionsCompatible("kb", "old")).isFalse();
        assertThat(indexer.vectorDimensionsCompatible("kb", "current")).isTrue();
        assertThat(indexer.vectorDimensionsCompatible("kb", "missing")).isTrue();
    }

    @Test
    void repairDocumentSkipsDeleteAndUpsertWhenSnapshotVectorDimensionMismatches() {
        VectorIndex vectorIndex = mock(VectorIndex.class);
        LexicalIndex lexicalIndex = mock(LexicalIndex.class);
        BuildRepository builds = mock(BuildRepository.class);
        CatalogRepository catalog = mock(CatalogRepository.class);
        ContentRepository content = mock(ContentRepository.class);
        Instant now = Instant.now();
        Snapshot snapshot = new Snapshot("snap-old", "kb", null, "PUBLISHED", 1, 1,
                Map.of("docRevisions", Map.of("doc-1", "rev-1")), now, now);
        DocumentRecord doc = new DocumentRecord("doc-1", "kb", "标题", null, null, "md", List.of(), List.of(),
                "rev-1", null, "alice", now, now, now, "rev-1", "snap-old", Map.of());
        Chunk chunk = new Chunk("chunk-1", "rev-1", "doc-1", "kb", 0, "内容", 2, null, null, "PARENT_CHILD",
                "v1", "章节", null, null, List.of(), null, 1, now);
        when(builds.findSnapshot("snap-old")).thenReturn(Optional.of(snapshot));
        when(vectorIndex.indexExists("kb", "snap-old")).thenReturn(true);
        when(lexicalIndex.indexExists("kb", "snap-old")).thenReturn(true);
        when(catalog.findDocument("doc-1", false)).thenReturn(Optional.of(doc));
        when(content.findChunksByRevision("rev-1")).thenReturn(List.of(chunk));
        when(content.findEmbedding("chunk-1")).thenReturn(Optional.of(new float[1024]));
        when(vectorIndex.embeddingDimensions("kb", "snap-old")).thenReturn(384);
        SnapshotIndexer indexer = indexer(vectorIndex, builds, catalog, content, lexicalIndex);

        assertThat(indexer.repairDocument("kb", "snap-old", "doc-1")).isZero();
        verify(vectorIndex, never()).deleteByDocument(anyString(), anyString(), anyString());
        verify(vectorIndex, never()).upsertEntries(anyString(), anyString(), any());
        verify(lexicalIndex, never()).deleteByDocument(anyString(), anyString(), anyString());
    }
}
