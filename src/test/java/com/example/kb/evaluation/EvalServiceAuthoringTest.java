package com.example.kb.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.kb.common.Actor;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.EvalQuestion;
import com.example.kb.domain.Snapshot;
import com.example.kb.generation.GenerationService;
import com.example.kb.index.SnapshotIndexer;
import com.example.kb.index.vector.VectorIndex;
import com.example.kb.observability.MetricsService;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.EvalRepository;
import com.example.kb.retrieval.Candidate;
import com.example.kb.retrieval.RetrievalService;
import com.example.kb.retrieval.SearchOutcome;
import com.example.kb.security.AclService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;

class EvalServiceAuthoringTest {

    private final Actor actor = new Actor("alice", Set.of("admin"));
    private final Snapshot snapshot = new Snapshot("snap-1", "kb-1", "task-1", "VALIDATED", 4, 2,
            Map.of(), Instant.now(), Instant.now());
    private EvalService service;
    private ContentRepository content;
    private SnapshotIndexer indexer;
    private CatalogRepository catalog;
    private RetrievalService retrieval;
    private EvalRepository evalRepo;

    private static Chunk chunk(String id, String docId, String revId, int ordinal, String section, String text) {
        return new Chunk(id, revId, docId, "kb-1", ordinal, text, 20, null, null, "PARENT_CHILD", "v1",
                section, 1, null, List.of(), null, 1, Instant.now());
    }

    private static DocumentRecord doc(String id, String title) {
        return new DocumentRecord(id, "kb-1", title, "s3://" + id, title + ".md", "MD", List.of(), List.of(),
                null, null, "alice", Instant.now(), Instant.now(), null, null, null, Map.of());
    }

    @BeforeEach
    void setUp() {
        KbProperties props = new KbProperties();
        evalRepo = mock(EvalRepository.class);
        BuildRepository builds = mock(BuildRepository.class);
        catalog = mock(CatalogRepository.class);
        content = mock(ContentRepository.class);
        indexer = mock(SnapshotIndexer.class);
        retrieval = mock(RetrievalService.class);
        AclService acl = mock(AclService.class);
        service = new EvalService(props, evalRepo, builds, catalog, content, indexer, retrieval,
                mock(GenerationService.class), mock(VectorIndex.class), mock(EmbeddingModel.class),
                mock(MetricsService.class), mock(EvalQuestionSeeder.class), acl, mock(ExecutorService.class));

        when(builds.latestValidSnapshot("kb-1")).thenReturn(Optional.of(snapshot));
        when(builds.listSnapshotsByKb("kb-1")).thenReturn(List.of(snapshot));
        when(indexer.targetRevisions(snapshot)).thenReturn(Map.of("doc-1", "rev-1", "doc-2", "rev-2"));
        when(catalog.findDocument("doc-1", false)).thenReturn(Optional.of(doc("doc-1", "Java面试")));
        when(catalog.findDocument("doc-2", false)).thenReturn(Optional.of(doc("doc-2", "网上面经")));
        Chunk parent = new Chunk("parent-1", "rev-1", "doc-1", "kb-1", 0, "父块内容", 20, null, null,
                "PARENT_CHILD", "v1", "Q1 问题", 1, null, List.of(), null, 1, Instant.now());
        Chunk leaf1 = new Chunk("c1", "rev-1", "doc-1", "kb-1", 1, "【Q1 问题】Java 的线程状态有 NEW、RUNNABLE 等六种。",
                20, null, null, "PARENT_CHILD", "v1", "Q1 问题", 1, "parent-1", List.of(), null, 1, Instant.now());
        Chunk leaf2 = new Chunk("c2", "rev-1", "doc-1", "kb-1", 2, "【Q2 问题】StringBuilder 没有 synchronized 锁。",
                20, null, null, "PARENT_CHILD", "v1", "Q2 问题", 1, "parent-1", List.of(), null, 1, Instant.now());
        Chunk other = chunk("c3", "doc-2", "rev-2", 1, "Q9 问题", "【Q9 问题】Java 的线程状态有 NEW、RUNNABLE 等六种。");
        when(content.findChunksByRevision("rev-1")).thenReturn(List.of(parent, leaf1, leaf2));
        when(content.findChunksByRevision("rev-2")).thenReturn(List.of(other));
        when(content.findChunk("c1")).thenReturn(Optional.of(leaf1));
        when(content.findChunk("c2")).thenReturn(Optional.of(leaf2));
        when(content.findChunk("c3")).thenReturn(Optional.of(other));
        when(evalRepo.listQuestionsByKb("kb-1", null, 2000, 0)).thenReturn(List.of(
                new EvalQuestion("old-1", "v1", "线程有哪几种状态?", List.of(), List.of("doc-1"), "线程状态", "KEYWORD", null, "kb-1")));
    }

    @Test
    void previewQuestionResolvesAnchorsAndWarnsAboutOtherDocsAndDuplicates() {
        EvalQuestion q = new EvalQuestion(null, "v1", "线程有哪几种状态?", List.of(), List.of("doc-1"),
                "线程状态有 NEW", "KEYWORD", null, "kb-1");
        Map<String, Object> preview = service.previewQuestion("kb-1", q, actor);

        assertThat(preview.get("valid")).isEqualTo(true);
        assertThat((List<Object>) preview.get("resolvedChunkIds")).containsExactly("c1");
        assertThat(preview.get("snippetHitCount")).isEqualTo(1);
        assertThat((List<?>) preview.get("otherDocs")).hasSize(1);
        assertThat((List<?>) preview.get("warnings")).anySatisfy(w -> assertThat(String.valueOf(w)).contains("网上面经"));
        assertThat((List<Object>) preview.get("duplicateQuestionIds")).containsExactly("old-1");
    }

    @Test
    void previewQuestionRejectsUnresolvableSnippet() {
        EvalQuestion q = new EvalQuestion(null, "v1", "不相关问题", List.of(), List.of("doc-1"),
                "根本不存在的片段", "SEMANTIC", null, "kb-1");
        Map<String, Object> preview = service.previewQuestion("kb-1", q, actor);

        assertThat(preview.get("valid")).isEqualTo(false);
        assertThat((List<?>) preview.get("errors")).anySatisfy(e -> assertThat(String.valueOf(e)).contains("期望片段未命中"));
    }

    @Test
    void outlineGroupsLeafChunksBySectionAndExcludesParents() {
        Map<String, Object> outline = service.outline("kb-1", actor);
        assertThat(outline.get("snapshotId")).isEqualTo("snap-1");
        List<?> docs = (List<?>) outline.get("docs");
        assertThat(docs).hasSize(2);
        Map<?, ?> doc1 = docs.stream().map(m -> (Map<?, ?>) m)
                .filter(m -> "doc-1".equals(m.get("docId"))).findFirst().orElseThrow();
        assertThat(doc1.get("docId")).isEqualTo("doc-1");
        assertThat(doc1.get("chunkCount")).isEqualTo(2);
        assertThat((List<?>) doc1.get("sections")).hasSize(2);
    }

    @Test
    void suggestChunksBrowsesDocumentAndUsesRetrievalForQuery() {
        List<Map<String, Object>> browse = service.suggestChunks("kb-1", "", "doc-1", "synchronized", null, 10, actor);
        assertThat(browse).extracting(m -> m.get("chunkId")).containsExactly("c2");

        Candidate candidate = new Candidate("c1", "doc-1", "rev-1", "kb-1",
                "【Q1 问题】Java 的线程状态有 NEW、RUNNABLE 等六种。", "Q1 问题", 1, null,
                "v1", "e1", 1, "dense", 0.9, 1, 0.8, 0.7, 1, false, "Java面试");
        SearchOutcome outcome = new SearchOutcome("t1", "kb-1", "线程状态", "SEMANTIC", false, false,
                List.of(), List.of(candidate), List.of(), List.of(), List.of(), Map.of(), 10, "线程状态",
                List.of("e1"), 12.0, false);
        when(retrieval.searchOnSnapshot(eq("kb-1"), eq("snap-1"), eq("线程状态"), anyInt(), eq(actor))).thenReturn(outcome);
        List<Map<String, Object>> suggested = service.suggestChunks("kb-1", "线程状态", null, null, null, 5, actor);
        assertThat(suggested).hasSize(1);
        assertThat(suggested.get(0).get("chunkId")).isEqualTo("c1");
        assertThat(suggested.get(0).get("docTitle")).isEqualTo("Java面试");
    }
}
