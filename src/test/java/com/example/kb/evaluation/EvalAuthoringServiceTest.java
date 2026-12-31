package com.example.kb.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.kb.common.Actor;
import com.example.kb.config.KbChatModel;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.Snapshot;
import com.example.kb.index.SnapshotIndexer;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.security.AclService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

class EvalAuthoringServiceTest {

    private final Actor actor = new Actor("alice", Set.of("admin"));
    private final Snapshot snapshot = new Snapshot("snap-1", "kb-1", "task-1", "VALIDATED", 1, 1,
            Map.of(), Instant.now(), Instant.now());
    private final DocumentRecord doc = new DocumentRecord("doc-1", "kb-1", "Java面试", "s3://doc-1", "Java面试.md",
            "MD", List.of(), List.of(), null, null, "alice", Instant.now(), Instant.now(), null, null, null, Map.of());
    private final Chunk chunk = new Chunk("c1", "rev-1", "doc-1", "kb-1", 1,
            "【Q13. StringBuilder 和 StringBuffer 的区别?】StringBuilder 没有 synchronized 锁，单线程更快。",
            30, null, null, "PARENT_CHILD", "v1", "Q13. StringBuilder 和 StringBuffer 的区别?", 1,
            null, List.of(), null, 1, Instant.now());

    private EvalAuthoringService service(KbChatModel chatModel) {
        EvalService evalService = mock(EvalService.class);
        CatalogRepository catalog = mock(CatalogRepository.class);
        SnapshotIndexer indexer = mock(SnapshotIndexer.class);
        AclService acl = mock(AclService.class);
        when(evalService.authoringSnapshot("kb-1")).thenReturn(snapshot);
        when(evalService.leafChunks("rev-1")).thenReturn(List.of(chunk));
        when(evalService.previewQuestion(eq("kb-1"), any(), eq(actor))).thenReturn(Map.of(
                "valid", true, "errors", List.of(), "warnings", List.of(), "otherDocs", List.of(), "resolvedCount", 1));
        when(catalog.findDocument("doc-1", false)).thenReturn(Optional.of(doc));
        when(indexer.targetRevisions(snapshot)).thenReturn(Map.of("doc-1", "rev-1"));
        KbProperties props = new KbProperties();
        props.setModel(Map.of("generation", new KbProperties.ModelProps()));
        return new EvalAuthoringService(props, evalService, catalog, indexer, chatModel, acl);
    }

    @Test
    void parsesJsonArrayAndObjectEnvelopeFromModelOutput() {
        List<Map<String, Object>> array = EvalAuthoringService.parseDraftJson(
                "```json\n[{\"query\":\"Q1\",\"category\":\"KEYWORD\",\"expectedSnippet\":\"原文片段\"}]\n```");
        assertThat(array).hasSize(1);
        assertThat(array.get(0).get("query")).isEqualTo("Q1");

        List<Map<String, Object>> envelope = EvalAuthoringService.parseDraftJson(
                "{\"questions\":[{\"query\":\"Q2\",\"category\":\"SEMANTIC\",\"expected_snippet\":\"片段\"}]}");
        assertThat(envelope).hasSize(1);
        assertThat(envelope.get(0).get("expected_snippet")).isEqualTo("片段");
        assertThat(EvalAuthoringService.parseDraftJson("not json")).isEmpty();
    }

    @Test
    void deriveSnippetAndHeuristicQuestionProduceUsableAnchors() {
        assertThat(EvalAuthoringService.deriveSnippet("【章节】这是原文片段。")).isEqualTo("这是原文片段。");
        assertThat(EvalAuthoringService.deriveSnippet("【章节】" + "很长的内容".repeat(30))).hasSizeLessThanOrEqualTo(81);
        assertThat(EvalAuthoringService.heuristicQuestion("Java面试", "文档 > Q13. StringBuilder 和 StringBuffer 的区别?"))
                .isEqualTo("StringBuilder 和 StringBuffer 的区别?");
        assertThat(EvalAuthoringService.heuristicQuestion("Java面试", "文档 > 并发编程")).contains("并发编程");
    }

    @Test
    void generateDraftsUsesModelOutputAndKeepsOnlyEditableDrafts() {
        KbChatModel chatModel = mock(KbChatModel.class);
        String json = "[{\"query\":\"为什么 StringBuilder 单线程更快?\",\"category\":\"RELATIONAL\","
                + "\"expectedSnippet\":\"StringBuilder 没有 synchronized 锁\",\"note\":\"模型草稿\"}]";
        when(chatModel.call(any(Prompt.class))).thenReturn(
                new ChatResponse(List.of(new Generation(new AssistantMessage(json)))));
        EvalAuthoringService service = service(chatModel);

        Map<String, Object> result = service.generateDrafts("kb-1",
                List.of(new EvalAuthoringService.SectionRef("doc-1", "Q13. StringBuilder 和 StringBuffer 的区别?")),
                1, null, actor);

        assertThat(result.get("fallback")).isEqualTo(false);
        List<?> items = (List<?>) result.get("items");
        assertThat(items).hasSize(1);
        Map<?, ?> draft = (Map<?, ?>) items.get(0);
        assertThat(draft.get("query")).isEqualTo("为什么 StringBuilder 单线程更快?");
        assertThat(draft.get("category")).isEqualTo("RELATIONAL");
        assertThat(draft.get("expectedSnippet")).isEqualTo("StringBuilder 没有 synchronized 锁");
        assertThat((List<Object>) draft.get("expectedDocIds")).containsExactly("doc-1");
        assertThat(draft.get("valid")).isEqualTo(true);
    }

    @Test
    void generateDraftsFallsBackToRuleDraftWhenModelFails() {
        KbChatModel chatModel = mock(KbChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenThrow(new IllegalStateException("model down"));
        EvalAuthoringService service = service(chatModel);

        Map<String, Object> result = service.generateDrafts("kb-1",
                List.of(new EvalAuthoringService.SectionRef("doc-1", "Q13. StringBuilder 和 StringBuffer 的区别?")),
                1, null, actor);

        assertThat(result.get("fallback")).isEqualTo(true);
        Map<?, ?> draft = (Map<?, ?>) ((List<?>) result.get("items")).get(0);
        assertThat(String.valueOf(draft.get("query"))).contains("StringBuilder");
        assertThat(String.valueOf(draft.get("expectedSnippet"))).contains("synchronized");
        assertThat(draft.get("heuristic")).isEqualTo(true);
    }
}
