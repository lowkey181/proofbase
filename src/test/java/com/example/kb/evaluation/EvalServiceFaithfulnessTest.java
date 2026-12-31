package com.example.kb.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.kb.config.KbProperties;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.EvalQuestion;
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
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;

class EvalServiceFaithfulnessTest {

    private static Chunk chunk(String id, String content) {
        return chunk(id, content, "Q14", null);
    }

    private static Chunk chunk(String id, String content, String section, String parentId) {
        return new Chunk(id, "rev-1", "doc-1", "kb-1", 0, content, 20, null, null, "PARENT_CHILD", "v1",
                section, 1, parentId, List.of(), null, 1, Instant.now());
    }

    private static GenerationService.Citation citation(int index, String chunkId) {
        return new GenerationService.Citation(index, chunkId, "doc-1", "title", 1, "section", "quote");
    }

    private static GenerationService.QueryResponse response(String answer, List<GenerationService.Citation> citations,
                                                            boolean insufficient) {
        return new GenerationService.QueryResponse(answer, citations, insufficient, "trace-1", null, "QA", false,
                false, List.of(), 10.0, null, 10, 5, 0.0, "model", List.of(), false, null, null);
    }

    private static EvalService serviceWith(ContentRepository content) {
        return new EvalService(new KbProperties(), mock(EvalRepository.class), mock(BuildRepository.class),
                mock(CatalogRepository.class), content, mock(SnapshotIndexer.class), mock(RetrievalService.class),
                mock(GenerationService.class), mock(com.example.kb.index.vector.VectorIndex.class),
                mock(EmbeddingModel.class), mock(com.example.kb.observability.MetricsService.class),
                mock(EvalQuestionSeeder.class), mock(com.example.kb.security.AclService.class),
                mock(ExecutorService.class));
    }

    @Test
    void faithfulnessUsesUnionOfCitedChunks() {
        ContentRepository content = mock(ContentRepository.class);
        when(content.findChunk("c1")).thenReturn(Optional.of(chunk("c1",
                "当 try 块中执行 return 时，会先计算 return 表达式的值并暂存起来。")));
        when(content.findChunk("c2")).thenReturn(Optional.of(chunk("c2",
                "转去执行 finally 块，finally 执行完毕后再把暂存的值真正返回给调用方。")));
        EvalService service = serviceWith(content);
        // 答案合并了两条引用；单个分块覆盖不了，并集可以。
        String answer = "先计算 return 表达式的值并暂存起来，然后执行 finally 块，执行完毕后把暂存的值真正返回给调用方。";
        double faith = service.computeFaithfulness(response(answer, List.of(citation(1, "c1"), citation(2, "c2")), false));
        assertThat(faith).isGreaterThanOrEqualTo(0.75);
    }

    @Test
    void faithfulnessHandlesMissingCitationsAndEmptyCitations() {
        ContentRepository content = mock(ContentRepository.class);
        when(content.findChunk("missing")).thenReturn(Optional.empty());
        EvalService service = serviceWith(content);
        assertThat(service.computeFaithfulness(response("任意答案", List.of(citation(1, "missing")), false))).isZero();
        assertThat(service.computeFaithfulness(response("任意答案", List.of(), true))).isZero();
        assertThat(service.computeFaithfulness(response("任意答案", List.of(citation(1, "c1")), true))).isZero();
        assertThat(service.computeFaithfulness(response("任意答案", List.of(), false))).isZero();
    }

    @Test
    void faithfulnessIncludesParentChunkContentUsedByContextAssembly() {
        ContentRepository content = mock(ContentRepository.class);
        when(content.findChunk("child")).thenReturn(Optional.of(chunk("child", "短子切片", "Q16", "parent")));
        when(content.findChunk("parent")).thenReturn(Optional.of(chunk("parent",
                "单例模式的核心三要素是私有构造器、私有静态实例、公共静态获取方法。", "Q16", null)));
        EvalService service = serviceWith(content);
        double faith = service.computeFaithfulness(response(
                "单例模式的核心三要素是私有构造器、私有静态实例、公共静态获取方法。",
                List.of(citation(1, "child")), false));
        assertThat(faith).isGreaterThanOrEqualTo(0.75);
    }

    @Test
    void citationInSameSectionAsExpectedAnchorCountsAsCorrect() {
        ContentRepository content = mock(ContentRepository.class);
        Chunk expected = chunk("c1", "核心三要素:私有构造器、私有静态实例、公共静态获取方法。", "Q16", null);
        Chunk related = chunk("c2", "单例模式是保证一个类只有一个实例,核心是私有构造、静态实例、静态获取方法。", "Q16", null);
        when(content.findChunk("c1")).thenReturn(Optional.of(expected));
        when(content.findChunk("c2")).thenReturn(Optional.of(related));
        EvalService service = serviceWith(content);
        EvalQuestion q = new EvalQuestion("q1", "v1", "单例模式的核心三要素是什么？", List.of("c1"),
                List.of("doc-1"), "核心三要素:私有构造器", "KEYWORD", null, "kb-1");
        int[] stats = service.citationStats(response("答案",
                List.of(citation(1, "c1"), citation(2, "c2")), false), java.util.Set.of("c1"), q);
        assertThat(stats).containsExactly(2, 2);
    }

    @Test
    void citationInDescendantSubsectionCountsAsCorrectForExpectedSection() {
        ContentRepository content = mock(ContentRepository.class);
        Chunk expected = chunk("c1", "MySQL 事务隔离级别包括读未提交、读已提交、可重复读、串行化。", "Q6. MySQL 的事务隔离级别", null);
        Chunk subsection = chunk("c2", "InnoDB 用 MVCC 实现一致性读，快照读下幻读靠 MVCC 解决。",
                "Q6. MySQL 的事务隔离级别 > 深入追问:MVCC、快照读与当前读", null);
        when(content.findChunk("c1")).thenReturn(Optional.of(expected));
        when(content.findChunk("c2")).thenReturn(Optional.of(subsection));
        EvalService service = serviceWith(content);
        EvalQuestion q = new EvalQuestion("q1", "v1", "MySQL 的事务隔离级别有哪些？", List.of("c1"),
                List.of("doc-1"), "MySQL 事务隔离级别包括读未提交", "KEYWORD", null, "kb-1");
        int[] stats = service.citationStats(response("答案",
                List.of(citation(1, "c1"), citation(2, "c2")), false), java.util.Set.of("c1"), q);
        assertThat(stats).containsExactly(2, 2);
    }
}
