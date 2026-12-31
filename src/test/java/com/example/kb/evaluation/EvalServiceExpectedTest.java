package com.example.kb.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.kb.config.KbProperties;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.EvalQuestion;
import com.example.kb.domain.Snapshot;
import com.example.kb.generation.GenerationService;
import com.example.kb.index.SnapshotIndexer;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.EvalRepository;
import com.example.kb.retrieval.RetrievalService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;

class EvalServiceExpectedTest {

    private static Chunk chunk(String id, String parentId, String content) {
        return new Chunk(id, "rev-1", "doc-1", "kb-1", 0, content, 20, null, null, "PARENT_CHILD", "v1",
                "Q13", 1, parentId, List.of(), null, 1, Instant.now());
    }

    @Test
    void expectedSetUsesOnlyIndexedLeafChunksAndHonoursExplicitChunkIds() {
        KbProperties props = new KbProperties();
        ContentRepository content = mock(ContentRepository.class);
        SnapshotIndexer indexer = mock(SnapshotIndexer.class);
        EvalService service = new EvalService(props, mock(EvalRepository.class), mock(BuildRepository.class),
                mock(CatalogRepository.class), content, indexer, mock(RetrievalService.class),
                mock(GenerationService.class), mock(com.example.kb.index.vector.VectorIndex.class),
                mock(EmbeddingModel.class), mock(com.example.kb.observability.MetricsService.class),
                mock(EvalQuestionSeeder.class), mock(com.example.kb.security.AclService.class),
                mock(ExecutorService.class));
        Snapshot snapshot = new Snapshot("snap-1", "kb-1", "task-1", "VALIDATED", 2, 1, Map.of(), Instant.now(), Instant.now());
        when(indexer.targetRevisions(snapshot)).thenReturn(Map.of("doc-1", "rev-1"));
        Chunk parent = chunk("parent-1", null, "因为没有加 synchronized 锁，少了加锁开销。");
        Chunk child = chunk("child-1", "parent-1", "因为没有加 synchronized 锁，少了加锁开销。");
        when(content.findChunksByRevision("rev-1")).thenReturn(List.of(parent, child));
        when(content.findChunk(anyString())).thenAnswer(inv -> {
            String id = inv.getArgument(0);
            if ("parent-1".equals(id)) return java.util.Optional.of(parent);
            if ("child-1".equals(id)) return java.util.Optional.of(child);
            return java.util.Optional.empty();
        });

        // 同时匹配父分块和子分块的片段，只能解析到建了索引的叶子分块
        EvalQuestion bySnippet = new EvalQuestion("q1", "v1", "为什么 StringBuilder 更快?", List.of(),
                List.of("doc-1"), "synchronized 锁", "RELATIONAL", null, "kb-1");
        assertThat(service.resolveExpected(snapshot, bySnippet)).containsExactly("child-1");

        // 只给了 chunk id（没有片段）时，父分块 id 仍会归一到它的叶子子分块
        EvalQuestion byChunk = new EvalQuestion("q2", "v1", "为什么更快?", List.of("parent-1"),
                List.of("doc-1"), null, "RELATIONAL", null, "kb-1");
        assertThat(service.resolveExpected(snapshot, byChunk)).containsExactly("child-1");

        // 匹配不到任何内容的片段不能退化成整篇文档
        EvalQuestion noMatch = new EvalQuestion("q3", "v1", "无关问题", List.of(), List.of("doc-1"),
                "不存在的片段", "SEMANTIC", null, "kb-1");
        assertThat(service.resolveExpected(snapshot, noMatch)).isEmpty();
    }

    @Test
    void documentAndSnippetAnchorTakesPriorityOverStaleChunkIds() {
        KbProperties props = new KbProperties();
        ContentRepository content = mock(ContentRepository.class);
        SnapshotIndexer indexer = mock(SnapshotIndexer.class);
        EvalService service = new EvalService(props, mock(EvalRepository.class), mock(BuildRepository.class),
                mock(CatalogRepository.class), content, indexer, mock(RetrievalService.class),
                mock(GenerationService.class), mock(com.example.kb.index.vector.VectorIndex.class),
                mock(EmbeddingModel.class), mock(com.example.kb.observability.MetricsService.class),
                mock(EvalQuestionSeeder.class), mock(com.example.kb.security.AclService.class),
                mock(ExecutorService.class));
        Snapshot snapshot = new Snapshot("snap-1", "kb-1", "task-1", "VALIDATED", 2, 1, Map.of(), Instant.now(), Instant.now());
        when(indexer.targetRevisions(snapshot)).thenReturn(Map.of("doc-1", "rev-1"));
        Chunk first = chunk("leaf-1", null, "一线城市住宿费每晚不超过600元。");
        Chunk second = chunk("leaf-2", null, "年假需提前3个工作日在OA系统提交申请。");
        when(content.findChunksByRevision("rev-1")).thenReturn(List.of(first, second));

        // expected_chunk_ids 指向 leaf-1，但 V-09 的文档+片段锚点匹配到 leaf-2：以片段为准。
        EvalQuestion question = new EvalQuestion("q-v09", "v1", "年假怎么申请?", List.of("leaf-1"),
                List.of("doc-1"), "年假需提前3个工作日", "KEYWORD", null, "kb-1");
        assertThat(service.resolveExpected(snapshot, question)).containsExactly("leaf-2");
    }

    @Test
    void explicitParentChunkIdsExpandToLeafChildrenWhenSnippetIsEmpty() {
        KbProperties props = new KbProperties();
        ContentRepository content = mock(ContentRepository.class);
        SnapshotIndexer indexer = mock(SnapshotIndexer.class);
        EvalService service = new EvalService(props, mock(EvalRepository.class), mock(BuildRepository.class),
                mock(CatalogRepository.class), content, indexer, mock(RetrievalService.class),
                mock(GenerationService.class), mock(com.example.kb.index.vector.VectorIndex.class),
                mock(EmbeddingModel.class), mock(com.example.kb.observability.MetricsService.class),
                mock(EvalQuestionSeeder.class), mock(com.example.kb.security.AclService.class),
                mock(ExecutorService.class));
        Snapshot snapshot = new Snapshot("snap-1", "kb-1", "task-1", "VALIDATED", 2, 1, Map.of(), Instant.now(), Instant.now());
        when(indexer.targetRevisions(snapshot)).thenReturn(Map.of("doc-1", "rev-1"));
        Chunk parent = chunk("parent-1", null, "事务隔离级别");
        Chunk child1 = chunk("child-1", "parent-1", "READ UNCOMMITTED 读未提交");
        Chunk child2 = chunk("child-2", "parent-1", "SERIALIZABLE 串行化");
        when(content.findChunksByRevision("rev-1")).thenReturn(List.of(parent, child1, child2));

        EvalQuestion byChunks = new EvalQuestion("q-chunks", "v1", "事务隔离级别有哪些?", List.of("parent-1"),
                List.of("doc-1"), null, "KEYWORD", null, "kb-1");
        assertThat(service.resolveExpected(snapshot, byChunks)).containsExactly("child-1", "child-2");

        EvalQuestion staleSnippet = new EvalQuestion("q-bad-snippet", "v1", "事务隔离级别有哪些?", List.of("parent-1"),
                List.of("doc-1"), "不存在的连续片段", "KEYWORD", null, "kb-1");
        assertThat(service.resolveExpected(snapshot, staleSnippet)).isEmpty();
    }
}
