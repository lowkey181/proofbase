package com.example.kb.evaluation;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** V-07/V-10：每个百分比都必须带分子和分母，报告才算有效。 */
public final class EvalReportValidator {

    private EvalReportValidator() {
    }

    public static List<String> validate(Map<String, Object> report) {
        List<String> errors = new ArrayList<>();
        if (report == null) {
            return List.of("report is null");
        }
        for (String key : List.of("runId", "hasBaseline", "current", "validation")) {
            if (!report.containsKey(key)) {
                errors.add("missing top-level field: " + key);
            }
        }
        Object current = report.get("current");
        if (!(current instanceof Map<?, ?> cur)) {
            errors.add("missing current metrics");
        } else {
            checkPath(cur, "retrieval.hitRateAtK", errors);
            checkPath(cur, "retrieval.recallAtK", errors);
            checkPath(cur, "generation.faithfulness", errors);
            checkPath(cur, "generation.answerAccuracy", errors);
            checkPath(cur, "generation.citationAccuracy", errors);
            checkPath(cur, "endToEnd.latencyMs", errors);
            checkPath(cur, "endToEnd.cost", errors);
            checkRates(cur, "current", errors);
        }
        boolean hasBaseline = Boolean.TRUE.equals(report.get("hasBaseline"));
        if (!hasBaseline) {
            Object note = report.get("baselineNote");
            if (note == null || !String.valueOf(note).contains("无基线")) {
                errors.add("no-baseline report must be labelled 无基线");
            }
        } else {
            Object comparison = report.get("comparison");
            if (!(comparison instanceof Map<?, ?> comp)) {
                errors.add("hasBaseline=true but comparison is missing");
            } else {
                Object matrix = comp.get("matrix");
                if (!(matrix instanceof Map<?, ?> m)) {
                    errors.add("comparison.matrix is missing");
                } else {
                    for (String cell : List.of("beforeRightAfterRight", "beforeRightAfterWrong", "beforeWrongAfterRight", "beforeWrongAfterWrong")) {
                        if (!m.containsKey(cell)) {
                            errors.add("comparison.matrix missing cell: " + cell);
                        }
                    }
                }
                Object fp = comp.get("falsePositive");
                if (!(fp instanceof Map<?, ?> f) || !f.containsKey("numerator") || !f.containsKey("denominator")) {
                    errors.add("comparison.falsePositive must carry numerator and denominator");
                }
                Object pct = comp.get("percentages");
                if (!(pct instanceof Map<?, ?> p) || p.isEmpty()) {
                    errors.add("comparison.percentages is missing");
                } else {
                    for (Map.Entry<?, ?> e : p.entrySet()) {
                        if (!(e.getValue() instanceof Map<?, ?> rate) || !rate.containsKey("numerator") || !rate.containsKey("denominator")) {
                            errors.add("percentage " + e.getKey() + " missing numerator or denominator");
                        }
                    }
                }
            }
        }
        return errors;
    }

    private static void checkPath(Map<?, ?> root, String path, List<String> errors) {
        Object cur = root;
        for (String part : path.split("\\.")) {
            if (!(cur instanceof Map<?, ?> m) || !m.containsKey(part)) {
                errors.add("missing metric: " + path);
                return;
            }
            cur = m.get(part);
        }
    }

    private static void checkRates(Object node, String path, List<String> errors) {
        if (node instanceof Map<?, ?> m) {
            if (m.containsKey("value") && (!m.containsKey("numerator") || !m.containsKey("denominator"))) {
                errors.add("rate without numerator/denominator at " + path);
            }
            for (Map.Entry<?, ?> e : m.entrySet()) {
                checkRates(e.getValue(), path + "." + e.getKey(), errors);
            }
        } else if (node instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                checkRates(list.get(i), path + "[" + i + "]", errors);
            }
        }
    }

    public static void requireValid(Map<String, Object> report) {
        List<String> errors = validate(report);
        if (!errors.isEmpty()) {
            throw new KbException(ErrorCode.EVAL_REPORT_INVALID, "评测报告校验失败: " + String.join("; ", errors));
        }
    }
}
