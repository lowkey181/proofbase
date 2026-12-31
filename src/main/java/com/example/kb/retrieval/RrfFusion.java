package com.example.kb.retrieval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * R-04 倒数排名融合（RRF）。
 *
 * 为什么按排名而不是原始分数加权：BM25 是无上界的词法分数，余弦相似度在 [-1, 1]，
 * 图置信度在 [0, 1]，不同查询和路径之间量纲不可比。按查询归一化会引入不稳定性，
 * 还得按语料调权重。RRF 只用排名：score(d) = 各路径 1 / (k + rank_path(d)) 之和，
 * k 默认 60，用来压低头部排名的支配作用。参数少，某一路缺失（降级）时也稳。
 */
public final class RrfFusion {

    public static final int DEFAULT_K = 60;

    private RrfFusion() {
    }

    public static double contribution(int rank, int k) {
        return 1.0 / (k + Math.max(1, rank));
    }

    /**
     * @param rankedLists 每个列表已按自身分数排好序（rank 从 1 开始）
     */
    public static List<Candidate> fuse(List<List<Candidate>> rankedLists, int k) {
        int effectiveK = k > 0 ? k : DEFAULT_K;
        Map<String, Double> scores = new LinkedHashMap<>();
        Map<String, Candidate> byId = new LinkedHashMap<>();
        Map<String, Integer> bestRank = new LinkedHashMap<>();
        for (List<Candidate> list : rankedLists) {
            if (list == null) {
                continue;
            }
            int rank = 0;
            for (Candidate c : list) {
                rank++;
                String id = c.chunkId();
                scores.merge(id, contribution(rank, effectiveK), Double::sum);
                byId.putIfAbsent(id, c);
                bestRank.merge(id, rank, Math::min);
            }
        }
        List<Candidate> fused = new ArrayList<>();
        for (Map.Entry<String, Double> e : scores.entrySet()) {
            fused.add(byId.get(e.getKey()).withFused(e.getValue()));
        }
        fused.sort(Comparator.comparingDouble(Candidate::fusedScore).reversed()
                .thenComparingInt(c -> bestRank.getOrDefault(c.chunkId(), Integer.MAX_VALUE))
                .thenComparing(Candidate::chunkId));
        return fused;
    }
}
