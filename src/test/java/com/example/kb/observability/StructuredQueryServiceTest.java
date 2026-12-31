package com.example.kb.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.observability.StructuredQueryService.ColumnStats;
import com.example.kb.observability.StructuredQueryService.FilterSpec;
import com.example.kb.observability.StructuredQueryService.MetricSpec;
import com.example.kb.observability.StructuredQueryService.QueryPlan;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StructuredQueryServiceTest {

    private static final List<String> COLUMNS = List.of("岗位代码", "岗位名称", "招考数量", "岗位类别");
    private static final ColumnStats TEXT = new ColumnStats(625, 0);
    private static final ColumnStats NUMERIC = new ColumnStats(625, 625);

    private static QueryPlan plan(List<MetricSpec> metrics, List<String> dims, List<FilterSpec> filters,
                                  Map<String, ColumnStats> stats) {
        return StructuredQueryService.buildPlan("t1", COLUMNS, metrics, dims, filters, 100,
                col -> stats.getOrDefault(col, TEXT));
    }

    private static void assertPlaceholdersMatch(QueryPlan plan) {
        long placeholders = plan.sql.chars().filter(ch -> ch == '?').count();
        assertThat(placeholders).as(plan.sql).isEqualTo(plan.params.size());
    }

    @Test
    void countOnTextColumnNeverCastsToNumeric() {
        // Reproduces the reported failure: COUNT(岗位名称) + 岗位名称 = 助理讲师 used to cast text to double precision.
        QueryPlan plan = plan(
                List.of(new MetricSpec("COUNT", "岗位名称", null)),
                List.of(),
                List.of(new FilterSpec("岗位名称", "EQ", "助理讲师")),
                Map.of("岗位名称", TEXT));

        assertThat(plan.sql).contains("COUNT(NULLIF(btrim(r.values_json ->> ?), '')) AS count_1");
        assertThat(plan.sql).doesNotContain("DOUBLE PRECISION");
        assertThat(plan.sql).contains("(r.values_json ->> ?) = ?");
        assertThat(plan.params).containsExactly("岗位名称", "t1", "岗位名称", "助理讲师", 101);
        assertPlaceholdersMatch(plan);
    }

    @Test
    void sumOnTextColumnIsRejectedWithReadableValidationError() {
        assertThatThrownBy(() -> plan(
                List.of(new MetricSpec("SUM", "岗位名称", null)),
                List.of(),
                List.of(),
                Map.of("岗位名称", TEXT)))
                .isInstanceOf(KbException.class)
                .hasMessageContaining("岗位名称")
                .hasMessageContaining("数值列")
                .satisfies(err -> assertThat(((KbException) err).code()).isEqualTo(ErrorCode.VALIDATION_FAILED));

        assertThatThrownBy(() -> plan(
                List.of(new MetricSpec("AVG", "岗位名称", null)),
                List.of(),
                List.of(),
                Map.of()))
                .isInstanceOf(KbException.class)
                .hasMessageContaining("不是数值列");
    }

    @Test
    void sumOnNumericColumnUsesSafeCastAndNumericFilter() {
        QueryPlan plan = plan(
                List.of(new MetricSpec("SUM", "招考数量", null)),
                List.of("岗位类别"),
                List.of(new FilterSpec("招考数量", "GTE", "2")),
                Map.of("招考数量", NUMERIC, "岗位类别", TEXT));

        assertThat(plan.sql).contains(
                "SUM(CASE WHEN btrim(r.values_json ->> ?) ~ CAST(? AS text) "
                        + "THEN CAST(btrim(r.values_json ->> ?) AS DOUBLE PRECISION) END) AS sum_1");
        assertThat(plan.sql).contains("GROUP BY 1 ORDER BY dim_0");
        assertThat(plan.sql).contains("END >= ?");
        assertThat(plan.params).contains(2.0);
        assertPlaceholdersMatch(plan);
    }

    @Test
    void maxMinUseTextAggregateOnTextColumnsAndNumericAggregateOnNumericColumns() {
        QueryPlan textPlan = plan(
                List.of(new MetricSpec("MAX", "岗位名称", null)),
                List.of(),
                List.of(),
                Map.of("岗位名称", TEXT));
        assertThat(textPlan.sql).contains("MAX(NULLIF(btrim(r.values_json ->> ?), '')) AS max_1");
        assertThat(textPlan.sql).doesNotContain("DOUBLE PRECISION");

        QueryPlan numericPlan = plan(
                List.of(new MetricSpec("MIN", "招考数量", null)),
                List.of(),
                List.of(),
                Map.of("招考数量", NUMERIC));
        assertThat(numericPlan.sql).contains("MIN(CASE WHEN btrim(r.values_json ->> ?)");
        assertThat(numericPlan.sql).contains("AS DOUBLE PRECISION) END) AS min_1");
        assertPlaceholdersMatch(numericPlan);
    }

    @Test
    void textColumnComparisonUsesTextOperatorWithoutCast() {
        QueryPlan plan = plan(
                List.of(new MetricSpec("COUNT", "岗位名称", null)),
                List.of(),
                List.of(new FilterSpec("岗位名称", "GT", "助")),
                Map.of("岗位名称", TEXT));

        assertThat(plan.sql).contains("(r.values_json ->> ?) > ?");
        assertThat(plan.sql).doesNotContain("DOUBLE PRECISION");
        assertThat(plan.params).contains("助");
        assertPlaceholdersMatch(plan);
    }

    @Test
    void numericColumnFilterRequiresNumericValue() {
        assertThatThrownBy(() -> plan(
                List.of(new MetricSpec("COUNT", "岗位名称", null)),
                List.of(),
                List.of(new FilterSpec("招考数量", "GT", "abc")),
                Map.of("招考数量", NUMERIC)))
                .isInstanceOf(KbException.class)
                .hasMessageContaining("招考数量")
                .hasMessageContaining("不是有效数字")
                .satisfies(err -> assertThat(((KbException) err).code()).isEqualTo(ErrorCode.VALIDATION_FAILED));

        // 数值列上的 EQ 绑定数值（所以 "2" 能匹配存成 JSON 数字的 2 / 2.0）。
        QueryPlan eqPlan = plan(
                List.of(new MetricSpec("COUNT", "岗位名称", null)),
                List.of(),
                List.of(new FilterSpec("招考数量", "EQ", " 2.5 ")),
                Map.of("招考数量", NUMERIC));
        assertThat(eqPlan.params).contains(2.5);
        assertThat(eqPlan.sql).contains("= ?");
        assertPlaceholdersMatch(eqPlan);
    }

    @Test
    void dirtyCellsInNumericColumnAreIgnoredInsteadOfAborting() {
        // 数值里混一个文本单元格（"—"）时列仍算数值列（>= 50%）；CASE 保护把它转成 NULL。
        ColumnStats mostlyNumeric = new ColumnStats(10, 9);
        QueryPlan plan = plan(
                List.of(new MetricSpec("AVG", "招考数量", null)),
                List.of(),
                List.of(new FilterSpec("招考数量", "LTE", 3)),
                Map.of("招考数量", mostlyNumeric));
        assertThat(plan.sql).contains("CASE WHEN btrim(r.values_json ->> ?) ~ CAST(? AS text)");
        assertThat(plan.params).contains(3.0);
        assertPlaceholdersMatch(plan);
    }

    @Test
    void duplicateMetricAliasesAreRejectedCaseInsensitively() {
        assertThatThrownBy(() -> plan(
                List.of(new MetricSpec("SUM", "招考数量", "total"), new MetricSpec("AVG", "招考数量", "TOTAL")),
                List.of(),
                List.of(),
                Map.of("招考数量", NUMERIC)))
                .isInstanceOf(KbException.class)
                .hasMessageContaining("指标别名重复")
                .satisfies(err -> assertThat(((KbException) err).code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
    }

    @Test
    void yoyRequiresSingleDimensionAndSelectsAliasColumn() {
        assertThatThrownBy(() -> plan(
                List.of(new MetricSpec("YOY", "招考数量", "total")),
                List.of(),
                List.of(),
                Map.of("招考数量", NUMERIC)))
                .isInstanceOf(KbException.class)
                .hasMessageContaining("YOY");

        QueryPlan plan = plan(
                List.of(new MetricSpec("YOY", "招考数量", "total")),
                List.of("岗位类别"),
                List.of(),
                Map.of("招考数量", NUMERIC, "岗位类别", TEXT));
        assertThat(plan.sql).contains("AS total");
        assertThat(plan.sql).contains("SUM(");
        assertPlaceholdersMatch(plan);
    }
}
