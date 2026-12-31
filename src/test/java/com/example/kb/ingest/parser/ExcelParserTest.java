package com.example.kb.ingest.parser;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import com.example.kb.domain.ParsedTable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** D-05 / D-10：Excel 语义保留（多级表头、合并单元格、sheet 名、单位）。 */
class ExcelParserTest {

    private final ExcelParser parser = new ExcelParser();

    @Test
    void multiLevelHeadersArePreservedInRowRecords() throws Exception {
        byte[] bytes = Files.readAllBytes(Path.of("samples", "seed", "sales.xlsx"));
        ParsedDocument doc = parser.parse(bytes, "sales.xlsx");

        assertThat(doc.tables()).isNotEmpty();
        ParsedTable sheet2025 = doc.tables().stream().filter(t -> "2025年销售".equals(t.sheetName())).findFirst().orElseThrow();
        assertThat(sheet2025.columns()).contains("区域", "产品线", "上半年/收入(万元)", "上半年/成本(万元)",
                "下半年/收入(万元)", "下半年/成本(万元)");
        Map<String, Object> firstRow = sheet2025.rows().get(0);
        assertThat(firstRow).containsEntry("区域", "华东").containsEntry("产品线", "软件");

        assertThat(doc.blocks()).isNotEmpty();
        ParsedBlock block = doc.blocks().stream().filter(b -> b.content().contains("华东")).findFirst().orElseThrow();
        assertThat(block.content()).contains("上半年/收入(万元)").contains("1200");
        assertThat(block.sectionPath()).contains("2025年销售");
    }

    @Test
    void sheetsAreSeparatedAndUnitsDetected() throws Exception {
        byte[] bytes = Files.readAllBytes(Path.of("samples", "seed", "sales.xlsx"));
        ParsedDocument doc = parser.parse(bytes, "sales.xlsx");

        assertThat(doc.tables()).extracting(ParsedTable::sheetName)
                .contains("2025年销售", "2026年预测", "备注");
        ParsedTable prediction = doc.tables().stream().filter(t -> "2026年预测".equals(t.sheetName())).findFirst().orElseThrow();
        assertThat(prediction.columns()).anyMatch(c -> c.contains("毛利率(%)"));
        assertThat(prediction.unit()).isNotNull();
    }

    @Test
    void numericTableProducesOneBlockPerRow() throws Exception {
        byte[] bytes = Files.readAllBytes(Path.of("samples", "seed", "kpi_monthly.xlsx"));
        ParsedDocument doc = parser.parse(bytes, "kpi_monthly.xlsx");

        assertThat(doc.tables()).hasSize(2);
        ParsedTable summary = doc.tables().stream().filter(t -> "公司月度汇总".equals(t.sheetName())).findFirst().orElseThrow();
        assertThat(summary.columns()).contains("月份", "收入(万元)", "订单量");
        assertThat(summary.rows()).hasSize(24);
        assertThat(doc.blocks().stream().filter(b -> b.content().contains("2024-01")).findFirst().orElseThrow().content())
                .contains("收入(万元): 1020");
    }
}
