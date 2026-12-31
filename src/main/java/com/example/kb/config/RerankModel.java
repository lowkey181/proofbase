package com.example.kb.config;

import com.example.kb.common.TextUtil;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** 重排抽象：通过 kb.model.rerank 配置，替换实现不用动业务代码。 */
public interface RerankModel {

    /** 按输入顺序为每个 passage 返回一个相关性分数（越大越相关）。 */
    List<Double> score(String query, List<String> passages);

    String modelTag();

    /** 确定性的本地 reranker：词项覆盖率 + 精确子串加分 + 字符二元组重叠。 */
    class Local implements RerankModel {

        private final String modelTag;

        public Local(String modelTag) {
            this.modelTag = modelTag;
        }

        @Override
        public List<Double> score(String query, List<String> passages) {
            List<Double> scores = new ArrayList<>(passages.size());
            String normalizedQuery = TextUtil.normalize(query);
            for (String passage : passages) {
                scores.add(scoreOne(normalizedQuery, passage == null ? "" : passage));
            }
            return scores;
        }

        public static double scoreOne(String query, String passage) {
            if (query == null || query.isBlank() || passage == null || passage.isBlank()) {
                return 0.0;
            }
            String p = passage.toLowerCase();
            double bigramCoverage = TextUtil.lexicalCoverage(query, passage);
            double unigramCoverage = TextUtil.unigramCoverage(query, passage);
            String qLower = query.toLowerCase().trim();
            boolean exact = !qLower.isEmpty() && p.contains(qLower);
            double score = 0.55 * bigramCoverage + 0.45 * unigramCoverage;
            if (exact) {
                score = Math.max(score, 1.0);
            }
            return Math.max(0.0, Math.min(1.0, score));
        }

        @Override
        public String modelTag() {
            return modelTag;
        }
    }

    /** 排序辅助类，保留原始下标用于统计排名变化。 */
    static List<Integer> orderByScore(List<Double> scores) {
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < scores.size(); i++) {
            idx.add(i);
        }
        idx.sort(Comparator.comparingDouble((Integer i) -> scores.get(i)).reversed().thenComparingInt(i -> i));
        return idx;
    }
}
