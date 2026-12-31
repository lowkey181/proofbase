package com.example.kb.evaluation;

import java.util.List;
import java.util.Map;

/** 把校验通过的评测报告渲染成 Markdown（用于 docs/eval-report.md 和 CI 输出）。 */
public final class EvalReportRenderer {

    private EvalReportRenderer() {
    }

    @SuppressWarnings("unchecked")
    public static String markdown(Map<String, Object> report) {
        StringBuilder sb = new StringBuilder();
        sb.append("# 评测报告\n\n");
        sb.append("- runId: `").append(report.get("runId")).append("`\n");
        sb.append("- kbId: `").append(report.get("kbId")).append("`\n");
        sb.append("- snapshotId: `").append(report.get("snapshotId")).append("`\n");
        sb.append("- 评测集版本: `").append(report.get("evalSetVersion")).append("`\n");
        sb.append("- 代码版本: `").append(report.get("gitCommit")).append("`\n");
        sb.append("- 基线: ").append(Boolean.TRUE.equals(report.get("hasBaseline"))
                ? "`" + report.get("baselineRunId") + "`" : "无基线").append("\n\n");
        Object params = report.get("parameters");
        if (params instanceof Map<?, ?> pm) {
            sb.append("## 检索参数（评测集建立前的初始基线）\n\n| 参数 | 值 |\n|---|---|\n");
            for (Map.Entry<?, ?> e : pm.entrySet()) {
                sb.append("| ").append(e.getKey()).append(" | ").append(e.getValue()).append(" |\n");
            }
            sb.append('\n');
        }
        Object current = report.get("current");
        if (current instanceof Map<?, ?> cm) {
            sb.append("## 当前指标\n\n| 指标 | 分子 | 分母 | 数值 |\n|---|---|---|---|\n");
            appendRate(sb, "Recall@K", cm, "retrieval.recallAtK");
            appendRate(sb, "HitRate@K", cm, "retrieval.hitRateAtK");
            appendRate(sb, "MRR", cm, "retrieval.mrr");
            appendRate(sb, "NDCG@K", cm, "retrieval.ndcgAtK");
            appendRate(sb, "Faithfulness", cm, "generation.faithfulness");
            appendRate(sb, "答案正确率", cm, "generation.answerAccuracy");
            appendRate(sb, "引用准确率", cm, "generation.citationAccuracy");
            appendRate(sb, "ANN 近邻召回率", cm, "index.annRecall");
            sb.append('\n');
            appendSection(sb, "检索", cm.get("retrieval"));
            appendSection(sb, "生成", cm.get("generation"));
            appendSection(sb, "端到端", cm.get("endToEnd"));
            appendSection(sb, "评测闸门", cm.get("gate"));
            if (cm.get("performance") instanceof Map<?, ?> perf) {
                appendPerformance(sb, perf);
            }
        }
        if (Boolean.TRUE.equals(report.get("hasBaseline")) && report.get("comparison") instanceof Map<?, ?> comp) {
            sb.append("## 回归对比\n\n");
            if (comp.get("matrix") instanceof Map<?, ?> matrix) {
                sb.append("| 改前 \\ 改后 | 改后对 | 改后错 |\n|---|---|---|\n");
                sb.append("| 改前对 | ").append(matrix.get("beforeRightAfterRight")).append(" | ")
                        .append(matrix.get("beforeRightAfterWrong")).append(" |\n");
                sb.append("| 改前错 | ").append(matrix.get("beforeWrongAfterRight")).append(" | ")
                        .append(matrix.get("beforeWrongAfterWrong")).append(" |\n\n");
            }
            sb.append("- 可比题数: ").append(comp.get("comparableQuestions")).append(" / ").append(comp.get("totalQuestions")).append("\n");
            if (comp.get("percentages") instanceof Map<?, ?> pct) {
                for (Map.Entry<?, ?> e : pct.entrySet()) {
                    if (e.getValue() instanceof Map<?, ?> rate) {
                        sb.append("- ").append(e.getKey()).append(": ").append(rate.get("numerator")).append("/")
                                .append(rate.get("denominator")).append(" = ").append(fmt(rate.get("value"))).append("\n");
                    }
                }
            }
            if (comp.get("falsePositive") instanceof Map<?, ?> fp) {
                sb.append("- 误报条数: ").append(fp.get("numerator")).append("/").append(fp.get("denominator"))
                        .append(" = ").append(fmt(fp.get("value"))).append("\n");
            }
            if (comp.get("humanReview") instanceof Map<?, ?> hr) {
                sb.append("- 人工复核: 已复核 ").append(hr.get("reviewedCases")).append(" 条");
                if (hr.get("answerAccuracy") instanceof Map<?, ?> ans) {
                    sb.append("；答案正确率 ").append(ans.get("numerator")).append("/").append(ans.get("denominator"))
                            .append(" = ").append(fmt(ans.get("value")));
                }
                if (hr.get("citationAccuracy") instanceof Map<?, ?> cit) {
                    sb.append("；引用正确率 ").append(cit.get("numerator")).append("/").append(cit.get("denominator"))
                            .append(" = ").append(fmt(cit.get("value")));
                }
                sb.append("\n");
            }
            if (comp.get("regressions") instanceof List<?> regressions && !regressions.isEmpty()) {
                sb.append("- 回归题: ").append(regressions).append("\n");
            }
            sb.append('\n');
        } else {
            sb.append("## 回归对比\n\n无基线：仅输出当前指标。\n\n");
        }
        Object conditions = report.get("conditions");
        if (conditions != null) {
            sb.append("## 测试条件\n\n").append(conditions).append("\n\n");
        }
        sb.append("## 校验\n\n- 模板校验: ").append(report.get("validation")).append("\n");
        return sb.toString();
    }

    private static void appendRate(StringBuilder sb, String name, Map<?, ?> root, String path) {
        Object cur = root;
        for (String part : path.split("\\.")) {
            if (!(cur instanceof Map<?, ?> m)) {
                cur = null;
                break;
            }
            cur = m.get(part);
        }
        if (cur instanceof Map<?, ?> rate) {
            sb.append("| ").append(name).append(" | ").append(fmt(rate.get("numerator"))).append(" | ")
                    .append(fmt(rate.get("denominator"))).append(" | ").append(fmt(rate.get("value"))).append(" |\n");
        }
    }

    private static void appendSection(StringBuilder sb, String title, Object section) {
        if (section == null) {
            return;
        }
        sb.append("### ").append(title).append("\n\n```json\n")
                .append(com.example.kb.common.Json.toJson(section)).append("\n```\n\n");
    }

    /** 第 8 节性能目标：实测值、目标值和是否达标，以及测试条件。 */
    private static void appendPerformance(StringBuilder sb, Map<?, ?> perf) {
        sb.append("## 性能实测\n\n| 指标 | 实测 | 目标 | 结论 |\n|---|---|---|---|\n");
        appendPerfRow(sb, "POST /api/search P99", perf.get("searchLatencyMs"), "p99", "targetP99Ms");
        appendPerfRow(sb, "POST /api/query/stream 首字节 P95", perf.get("streamFirstTokenMs"), "p95", "targetP95Ms");
        appendPerfRow(sb, "POST /api/query 同步 P99", perf.get("answerLatencyMs"), "p99", "targetP99Ms");
        if (perf.get("importThroughput") instanceof Map<?, ?> imp) {
            sb.append("| 批量导入吞吐 | ").append(fmt(imp.get("pagesPerHour"))).append(" 页/小时（")
                    .append(imp.get("pages")).append(" 页 / ").append(fmt(imp.get("buildSeconds"))).append(" 秒） | ≥ ")
                    .append(imp.get("targetPagesPerHour")).append(" 页/小时 | ")
                    .append(Boolean.TRUE.equals(imp.get("passed")) ? "达标" : "未达标").append(" |\n");
            if (imp.get("note") != null) {
                sb.append("\n- 吞吐口径: ").append(imp.get("note")).append("\n");
            }
        }
        if (perf.get("conditions") instanceof Map<?, ?> cond) {
            sb.append("\n### 测试条件\n\n");
            for (Map.Entry<?, ?> e : cond.entrySet()) {
                sb.append("- ").append(e.getKey()).append(": ").append(e.getValue() instanceof Map<?, ?> m
                        ? com.example.kb.common.Json.toJson(m) : e.getValue()).append("\n");
            }
        }
        sb.append('\n');
    }

    private static void appendPerfRow(StringBuilder sb, String name, Object block, String valueKey, String targetKey) {
        if (!(block instanceof Map<?, ?> m)) {
            return;
        }
        double value = m.get(valueKey) instanceof Number n ? n.doubleValue() : 0.0;
        Object target = m.get(targetKey);
        sb.append("| ").append(name).append(" | ").append(fmt(value)).append(" ms | ≤ ").append(target)
                .append(" ms | ").append(Boolean.TRUE.equals(m.get("passed")) ? "达标" : "未达标").append(" |\n");
    }

    private static String fmt(Object o) {
        if (o instanceof Number n) {
            return String.format("%.4f", n.doubleValue());
        }
        return String.valueOf(o);
    }
}
