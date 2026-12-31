package com.example.kb.ingest.parser;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** D-04：Markdown 标题变成层级化的 section_path，并挂到每个块上。 */
class MarkdownParserTest {

    private final MarkdownParser parser = new MarkdownParser();

    @Test
    void headingsProduceHierarchicalSectionPaths() throws Exception {
        byte[] bytes = Files.readAllBytes(Path.of("samples", "seed", "policy.md"));
        ParsedDocument doc = parser.parse(bytes, "policy.md");

        assertThat(doc.title()).isNotBlank();
        assertThat(doc.blocks()).isNotEmpty();
        assertThat(doc.blocks()).allSatisfy(b -> assertThat(b.sectionPath()).isNotBlank());

        String annualLeave = doc.blocks().stream()
                .filter(b -> b.content().contains("年假需提前3个工作日"))
                .map(ParsedBlock::sectionPath)
                .findFirst().orElseThrow();
        assertThat(annualLeave).contains(">");
        assertThat(doc.blocks().stream().filter(b -> b.content().contains("员工每年享有带薪年假") || b.content().contains("年假")))
                .isNotEmpty();
    }

    @Test
    void exceptionClausesStayInTheSameSection() {
        String md = """
                # 制度

                ## 年假

                员工每年享有带薪年假。

                例外：因突发疾病可先休假后补办手续。

                ## 病假

                病假需提供证明。
                """;
        ParsedDocument doc = parser.parse(md.getBytes(StandardCharsets.UTF_8), "t.md");

        assertThat(doc.blocks()).hasSizeGreaterThanOrEqualTo(3);
        ParsedBlock exception = doc.blocks().stream().filter(b -> b.content().startsWith("例外")).findFirst().orElseThrow();
        ParsedBlock annual = doc.blocks().stream().filter(b -> b.content().startsWith("员工每年")).findFirst().orElseThrow();
        assertThat(exception.sectionPath()).isEqualTo(annual.sectionPath());
        ParsedBlock sick = doc.blocks().stream().filter(b -> b.content().contains("病假需提供证明")).findFirst().orElseThrow();
        assertThat(sick.sectionPath()).isNotEqualTo(annual.sectionPath());
    }

    @Test
    void danglingLeadInLinesAreMergedWithFollowingBlock() {
        String md = """
                # 面试

                **答案要点:**

                - 年假需提前3个工作日申请。
                - 病假需提供证明。

                > 第一条要点,
                >
                > 第二条要点,
                >
                > 最后一条完整结束。
                """;
        ParsedDocument doc = parser.parse(md.getBytes(StandardCharsets.UTF_8), "t.md");

        assertThat(doc.blocks()).noneMatch(b -> b.content().trim().endsWith(":") || b.content().trim().endsWith(","));
        assertThat(doc.blocks()).anyMatch(b -> b.content().contains("答案要点") && b.content().contains("年假需提前3个工作日申请"));
        assertThat(doc.blocks()).anyMatch(b -> b.content().contains("第一条要点") && b.content().contains("最后一条完整结束"));
    }
}
