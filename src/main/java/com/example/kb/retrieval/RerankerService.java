package com.example.kb.retrieval;

import com.example.kb.common.TextUtil;
import com.example.kb.config.RerankModel;
import com.example.kb.observability.MetricsService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * R-05 重排服务：交叉编码器给融合后的 Top-N 打分，收敛到 Top-K，并记录重排前后的名次。
 * R-11：只要存在 exact_match 候选，精确匹配就固定排在最前（Top1 必须是精确命中）。
 */
@Service
public class RerankerService {

    private final RerankModel rerankModel;
    private final MetricsService metrics;

    public RerankerService(RerankModel rerankModel, MetricsService metrics) {
        this.rerankModel = rerankModel;
        this.metrics = metrics;
    }

    public record RankChange(String chunkId, int before, int after, double fusedScore, double rerankScore,
                             boolean exactMatch, boolean pinned) {
    }

    public record RerankOutcome(List<Candidate> candidates, List<RankChange> rankChanges, int inputCount,
                                int outputCount, String model) {
    }

    public RerankOutcome rerank(String query, List<Candidate> fused, int topN, int topK) {
        int poolSize = Math.min(Math.max(1, topN), fused.size());
        List<Candidate> pool = new ArrayList<>(fused.subList(0, poolSize));
        boolean hasExact = pool.stream().anyMatch(Candidate::exactMatch);
        List<String> passages = pool.stream().map(c -> TextUtil.truncate(c.content() == null ? "" : c.content(), 1200)).toList();
        List<Double> scores = rerankModel.score(query, passages);
        if (scores == null || scores.size() != pool.size()) {
            throw new IllegalStateException("rerank model returned unexpected score count");
        }
        Map<Integer, Double> scoreByPoolIdx = new LinkedHashMap<>();
        for (int i = 0; i < pool.size(); i++) {
            scoreByPoolIdx.put(i, scores.get(i));
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < pool.size(); i++) {
            order.add(i);
        }
        order.sort(Comparator.comparingDouble((Integer i) -> scoreByPoolIdx.get(i)).reversed().thenComparingInt(i -> i));

        List<Integer> finalOrder = new ArrayList<>();
        if (hasExact) {
            for (int i = 0; i < pool.size(); i++) {
                if (pool.get(i).exactMatch()) {
                    finalOrder.add(i);
                }
            }
            for (int idx : order) {
                if (!pool.get(idx).exactMatch()) {
                    finalOrder.add(idx);
                }
            }
        } else {
            finalOrder.addAll(order);
        }
        Map<Integer, Integer> rerankRank = new LinkedHashMap<>();
        for (int pos = 0; pos < order.size(); pos++) {
            rerankRank.put(order.get(pos), pos + 1);
        }
        List<Candidate> result = new ArrayList<>();
        Map<Integer, Integer> finalRank = new LinkedHashMap<>();
        int limit = Math.min(Math.max(1, topK), finalOrder.size());
        for (int pos = 0; pos < finalOrder.size(); pos++) {
            int poolIdx = finalOrder.get(pos);
            finalRank.put(poolIdx, pos + 1);
            if (pos < limit) {
                result.add(pool.get(poolIdx).withRerank(scoreByPoolIdx.get(poolIdx), pos + 1));
            }
        }
        List<RankChange> changes = new ArrayList<>();
        for (int i = 0; i < pool.size(); i++) {
            Candidate c = pool.get(i);
            int after = finalRank.getOrDefault(i, i + 1);
            boolean pinned = hasExact && c.exactMatch() && after <= limit;
            changes.add(new RankChange(c.chunkId(), i + 1, after, c.fusedScore(), scoreByPoolIdx.get(i), c.exactMatch(), pinned));
        }
        return new RerankOutcome(result, changes, pool.size(), result.size(), rerankModel.modelTag());
    }
}
