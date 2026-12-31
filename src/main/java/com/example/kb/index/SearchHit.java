package com.example.kb.index;

/** 单条召回路径的结果。score 的含义随路径不同（BM25 分数、余弦相似度、图权重）。 */
public record SearchHit(String chunkId, String documentId, String revisionId, String content, String sectionPath,
                        Integer pageNo, String parentChunkId, double score, String strategyVersion,
                        String embeddingVersion, int ordinal) {
}
