package com.example.kb.evaluation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** V-02/V-05 指标计算，明确给出分子和分母。 */
public final class MetricsCalculator {

    private MetricsCalculator() {
    }

    public static double recallAtK(List<String> retrieved, Set<String> expected, int k) {
        if (expected == null || expected.isEmpty()) {
            return 0.0;
        }
        int limit = Math.min(k, retrieved.size());
        int hit = 0;
        for (int i = 0; i < limit; i++) {
            if (expected.contains(retrieved.get(i))) {
                hit++;
            }
        }
        return (double) hit / expected.size();
    }

    public static boolean hitAtK(List<String> retrieved, Set<String> expected, int k) {
        int limit = Math.min(k, retrieved.size());
        for (int i = 0; i < limit; i++) {
            if (expected.contains(retrieved.get(i))) {
                return true;
            }
        }
        return false;
    }

    public static Integer firstHitRank(List<String> retrieved, Set<String> expected, int k) {
        int limit = Math.min(k, retrieved.size());
        for (int i = 0; i < limit; i++) {
            if (expected.contains(retrieved.get(i))) {
                return i + 1;
            }
        }
        return null;
    }

    public static double mrr(Integer firstHitRank) {
        return firstHitRank == null ? 0.0 : 1.0 / firstHitRank;
    }

    public static double ndcgAtK(List<String> retrieved, Set<String> expected, int k) {
        if (expected == null || expected.isEmpty()) {
            return 0.0;
        }
        int limit = Math.min(k, retrieved.size());
        double dcg = 0.0;
        for (int i = 0; i < limit; i++) {
            if (expected.contains(retrieved.get(i))) {
                dcg += 1.0 / (Math.log(i + 2) / Math.log(2));
            }
        }
        int idealHits = Math.min(expected.size(), k);
        double idcg = 0.0;
        for (int i = 0; i < idealHits; i++) {
            idcg += 1.0 / (Math.log(i + 2) / Math.log(2));
        }
        return idcg == 0 ? 0.0 : dcg / idcg;
    }

    public static double percentile(List<Double> values, double percentile) {
        if (values == null || values.isEmpty()) {
            return 0.0;
        }
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Double::compare);
        int n = sorted.size();
        int idx = (int) Math.ceil(percentile / 100.0 * n) - 1;
        idx = Math.max(0, Math.min(n - 1, idx));
        return sorted.get(idx);
    }

    public static double mean(List<Double> values) {
        if (values == null || values.isEmpty()) {
            return 0.0;
        }
        double sum = 0;
        for (double v : values) {
            sum += v;
        }
        return sum / values.size();
    }

    /** 带分子和分母的比率表；分母为 0 时 value 为 null。 */
    public static Map<String, Object> rate(double numerator, double denominator) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("numerator", numerator);
        m.put("denominator", denominator);
        m.put("value", denominator == 0 ? null : numerator / denominator);
        return m;
    }
}
