package com.example.kb.chunk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.example.kb.ingest.validate.ChunkGate;
import com.example.kb.observability.MetricsService;
import java.util.List;
import org.junit.jupiter.api.Test;

/** D-08：悬空碎片会先合并，避免分块校验让构建失败。 */
class ChunkerFallbackTest {

    @Test
    void mergeFragmentsRepairsDanglingColonAndCommaChunks() {
        ChunkGate gate = new ChunkGate(mock(MetricsService.class));
        Chunker chunker = new Chunker(null, gate, null, null, null, null);
        ChunkParams params = new ChunkParams("SEMANTIC", 400, 0.15, 1024, false, 0.72, 8);
        List<ChunkDraft> drafts = List.of(
                new ChunkDraft(0, "答案要点:", "Q1", 1, null, 5),
                new ChunkDraft(1, "• 明确说从零搭建并讲清职责。", "Q1", 1, null, 15),
                new ChunkDraft(2, "int x,", "Q1", 1, null, 3),
                new ChunkDraft(3, "int y; 结束。", "Q1", 1, null, 8),
                new ChunkDraft(4, "最后一段完整结束。", "Q1", 1, null, 10));
        assertThat(gate.validate(drafts, params).passed()).isFalse();

        List<ChunkDraft> merged = chunker.mergeFragments(drafts, params);
        assertThat(merged).isNotEmpty();
        assertThat(gate.validate(merged, params).passed()).isTrue();
        assertThat(merged).allSatisfy(d -> assertThat(d.content()).doesNotEndWith(":").doesNotEndWith(","));
    }
}
