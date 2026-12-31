package com.example.kb.ingest.validate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.kb.chunk.ChunkDraft;
import com.example.kb.chunk.ChunkParams;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.DocumentType;
import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import com.example.kb.observability.MetricsService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** D-07 / D-08：三个校验各自有独立的失败码和指标。 */
class GatesTest {

    private final MetricsService metrics = new MetricsService(new SimpleMeterRegistry());

    @Test
    void uploadGateRejectsEmptyFileAndFakePdf() throws Exception {
        UploadGate gate = new UploadGate(new KbProperties(), metrics);

        assertCode(() -> gate.validate("empty.md", new byte[0]), ErrorCode.INGEST_EMPTY_FILE);
        assertCode(() -> gate.validate("tool.exe", "MZ".getBytes(StandardCharsets.UTF_8)), ErrorCode.INGEST_UNSUPPORTED_TYPE);

        byte[] fakePdf = Files.readAllBytes(Path.of("samples", "seed", "fake.pdf"));
        assertCode(() -> gate.validate("fake.pdf", fakePdf), ErrorCode.INGEST_TYPE_MISMATCH);

        byte[] realMd = "# 标题\n\n内容".getBytes(StandardCharsets.UTF_8);
        assertThat(gate.validate("policy.md", realMd)).isEqualTo(DocumentType.MARKDOWN);
    }

    @Test
    void parseGateRejectsBlankPagesNoTextAndReplacementChars() {
        ParseGate gate = new ParseGate(new KbProperties(), metrics);

        ParsedDocument ok = new ParsedDocument("t", DocumentType.TEXT,
                List.of(new ParsedBlock("s", 1, "这是一段足够长的有效文本内容用于通过校验关卡。")), List.of(), 1, Map.of());
        assertThat(gate.validate(ok).passed()).isTrue();

        ParsedDocument blank = new ParsedDocument("t", DocumentType.PDF,
                List.of(new ParsedBlock("s", 1, "有效内容足够长足够长足够长足够长足够长。")), List.of(), 4,
                Map.of("pageCharCounts", List.of(100, 2, 2, 2)));
        ParseGate.GateResult blankResult = gate.validate(blank);
        assertThat(blankResult.passed()).isFalse();
        assertThat(blankResult.reason()).startsWith("BLANK_PAGE_RATIO");

        ParsedDocument noText = new ParsedDocument("t", DocumentType.PDF, List.of(), List.of(), 1, Map.of());
        assertThat(gate.validate(noText).reason()).isEqualTo("NO_TEXT_LAYER");

        String garbled = "正常文本" + "\uFFFD".repeat(20);
        ParsedDocument replacement = new ParsedDocument("t", DocumentType.TEXT,
                List.of(new ParsedBlock("s", 1, garbled)), List.of(), 1, Map.of());
        assertThat(gate.validate(replacement).reason()).startsWith("REPLACEMENT_CHAR_RATIO");
    }

    @Test
    void chunkGateDetectsEmptyOversizedAndNonStandaloneChunks() {
        ChunkGate gate = new ChunkGate(metrics);
        ChunkParams params = new ChunkParams("FIXED_WINDOW", 400, 0.15, 100, false, 0.72, 8);

        assertThat(gate.validate(List.of(), params).reason()).isEqualTo("EMPTY_RESULT");

        ChunkDraft oversized = new ChunkDraft(0, "这是一段超长的内容。", "s", 1, null, 500);
        assertThat(gate.validate(List.of(oversized), params).reason()).isEqualTo("OVERSIZED_CHUNK");

        ChunkDraft dangling = new ChunkDraft(0, "，这一块以逗号开头。", "s", 1, null, 10);
        assertThat(gate.validate(List.of(dangling), params).reason()).isEqualTo("NOT_STANDALONE");

        ChunkDraft good = new ChunkDraft(0, "员工每年享有带薪年假，需提前申请。", "s", 1, null, 15);
        assertThat(gate.validate(List.of(good), params).passed()).isTrue();
    }

    private static void assertCode(Runnable action, ErrorCode code) {
        assertThatThrownBy(action::run)
                .isInstanceOf(KbException.class)
                .extracting(e -> ((KbException) e).code())
                .isEqualTo(code);
    }
}
