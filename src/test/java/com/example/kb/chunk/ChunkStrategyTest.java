package com.example.kb.chunk;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import com.example.kb.domain.ParsedTable;
import com.example.kb.domain.DocumentType;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** C-02 / C-04：策略版本管理和各切分策略的行为。 */
class ChunkStrategyTest {

    private static final ChunkParams BASE = new ChunkParams(FixedWindowStrategy.NAME, 40, 0.15, 200, false, 0.72, 8);

    @Test
    void strategyVersionChangesWhenAnyParameterChanges() {
        ChunkStrategyRegistry registry = new ChunkStrategyRegistry(List.of(new FixedWindowStrategy()));
        ChunkParams same = new ChunkParams(FixedWindowStrategy.NAME, 40, 0.15, 200, false, 0.72, 8);
        ChunkParams otherWindow = new ChunkParams(FixedWindowStrategy.NAME, 60, 0.15, 200, false, 0.72, 8);

        String version = registry.versionOf(BASE);
        assertThat(version).isEqualTo(registry.versionOf(same));
        assertThat(version).startsWith(FixedWindowStrategy.NAME + "@v1-");
        assertThat(version).isNotEqualTo(registry.versionOf(otherWindow));
    }

    @Test
    void fixedWindowSplitsLongTextWithSequentialOrdinals() {
        String text = "第一句说明年假规则。".repeat(60);
        ParsedDocument doc = doc(List.of(new ParsedBlock("制度 > 年假", 1, text)));
        List<ChunkDraft> drafts = new FixedWindowStrategy().chunk(doc, BASE);

        assertThat(drafts).hasSizeGreaterThan(1);
        for (int i = 0; i < drafts.size(); i++) {
            assertThat(drafts.get(i).ordinal()).isEqualTo(i);
            assertThat(drafts.get(i).tokenCount()).isLessThanOrEqualTo(BASE.maxTokens());
            assertThat(drafts.get(i).content()).isNotBlank();
            assertThat(drafts.get(i).sectionPath()).isEqualTo("制度 > 年假");
        }
    }

    @Test
    void structuralClauseKeepsExceptionInSameChunk() {
        ParsedDocument doc = doc(List.of(
                new ParsedBlock("制度 > 年假", 1, "员工每年享有带薪年假。"),
                new ParsedBlock("制度 > 年假", 1, "例外：因突发疾病可先休假后补办手续。")));
        List<ChunkDraft> drafts = new StructuralClauseStrategy().chunk(doc, BASE);

        assertThat(drafts).hasSize(1);
        assertThat(drafts.get(0).content()).contains("员工每年享有带薪年假").contains("例外：因突发疾病可先休假后补办手续");
        assertThat(drafts.get(0).sectionPath()).isEqualTo("制度 > 年假");
    }

    @Test
    void parentChildLinksChildrenToParentOrdinal() {
        String text = "远程办公需提前申请并保持通讯畅通。".repeat(30);
        ParsedDocument doc = doc(List.of(new ParsedBlock("制度 > 远程办公", 2, text)));
        ChunkParams params = new ChunkParams(ParentChildStrategy.NAME, 30, 0.1, 120, true, 0.72, 8);

        List<ChunkDraft> drafts = new ParentChildStrategy().chunk(doc, params);

        assertThat(drafts).hasSizeGreaterThan(2);
        assertThat(drafts.stream().filter(d -> d.parentOrdinal() == null).count()).isGreaterThanOrEqualTo(1);
        assertThat(drafts.stream().filter(d -> d.parentOrdinal() != null).count()).isGreaterThanOrEqualTo(1);
        assertThat(drafts.stream().filter(d -> d.parentOrdinal() != null)
                .allMatch(d -> d.parentOrdinal() < drafts.size())).isTrue();
    }

    @Test
    void rowRecordUsesTableBlocksAsCompleteRecords() {
        ParsedDocument doc = doc(List.of(
                new ParsedBlock("sheet:公司月度汇总", null, "月份: 2024-01；收入(万元): 1020；订单量: 4080"),
                new ParsedBlock("sheet:公司月度汇总", null, "月份: 2024-02；收入(万元): 1040；订单量: 4160")));
        List<ChunkDraft> drafts = new RowRecordStrategy().chunk(doc, BASE);

        assertThat(drafts).hasSize(2);
        assertThat(drafts.get(0).content()).contains("月份: 2024-01").contains("收入(万元): 1020");
        assertThat(drafts.get(0).sectionPath()).isEqualTo("sheet:公司月度汇总");
    }

    private static ParsedDocument doc(List<ParsedBlock> blocks) {
        return new ParsedDocument("测试文档", DocumentType.MARKDOWN, blocks, List.<ParsedTable>of(), 1, Map.of());
    }

    @Test
    void semanticNormalizesDanglingBlocksAndGroupsBeforeGate() {
        // 历史解析的 revision 里可能还有以冒号/逗号结尾的引导块
        List<ParsedBlock> blocks = List.of(
                new ParsedBlock("面试 > Q1", 1, "答案要点:"),
                new ParsedBlock("面试 > Q1", 1, "• 明确说从零搭建。"));
        List<ParsedBlock> normalized = SemanticStrategy.normalizeBlocks(blocks);
        assertThat(normalized).hasSize(1);
        assertThat(normalized.get(0).content()).contains("答案要点:").contains("明确说从零搭建");

        // 不同章节的块绝不合并
        List<ParsedBlock> crossSection = List.of(
                new ParsedBlock("A", 1, "要点:"), new ParsedBlock("B", 1, "另一节内容。"));
        assertThat(SemanticStrategy.normalizeBlocks(crossSection)).hasSize(2);

        // 在表达式中间断开的语义组会带进下一组
        List<String> merged = SemanticStrategy.attachDangling(
                List.of("第一段完整结束。", "int x,", "int y;", "第二段完整结束。"), 1024);
        assertThat(merged).containsExactly("第一段完整结束。", "int x, int y;", "第二段完整结束。");

        SemanticStrategy strategy = new SemanticStrategy(new com.example.kb.config.LocalHashEmbeddingModel(384, "test@1"));
        ChunkParams params = new ChunkParams(SemanticStrategy.NAME, 400, 0.15, 1024, false, 0.72, 8);
        List<ChunkDraft> drafts = strategy.chunk(doc(blocks), params);
        assertThat(drafts).isNotEmpty();
        assertThat(drafts).allSatisfy(d -> assertThat(d.content()).doesNotEndWith(":").doesNotEndWith("："));
    }
}
