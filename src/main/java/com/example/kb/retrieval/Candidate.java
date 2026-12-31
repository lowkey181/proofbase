package com.example.kb.retrieval;

import com.example.kb.index.SearchHit;

/** 在召回 -> 融合 -> 重排 -> 组装之间流转的检索候选。 */
public record Candidate(String chunkId, String documentId, String revisionId, String kbId, String content,
                        String sectionPath, Integer pageNo, String parentChunkId, String strategyVersion,
                        String embeddingVersion, int ordinal, String path, double pathScore, int pathRank,
                        double fusedScore, Double rerankScore, Integer finalRank, boolean exactMatch,
                        String title) {

    public static Candidate fromHit(SearchHit hit, String kbId, String path, int rank) {
        return new Candidate(hit.chunkId(), hit.documentId(), hit.revisionId(), kbId, hit.content(), hit.sectionPath(),
                hit.pageNo(), hit.parentChunkId(), hit.strategyVersion(), hit.embeddingVersion(), hit.ordinal(), path,
                hit.score(), rank, 0.0, null, null, false, null);
    }

    public Candidate withFused(double score) {
        return new Candidate(chunkId, documentId, revisionId, kbId, content, sectionPath, pageNo, parentChunkId,
                strategyVersion, embeddingVersion, ordinal, path, pathScore, pathRank, score, rerankScore, finalRank,
                exactMatch, title);
    }

    public Candidate withRerank(Double score, Integer rank) {
        return new Candidate(chunkId, documentId, revisionId, kbId, content, sectionPath, pageNo, parentChunkId,
                strategyVersion, embeddingVersion, ordinal, path, pathScore, pathRank, fusedScore, score, rank,
                exactMatch, title);
    }

    public Candidate withExact(boolean exact) {
        return new Candidate(chunkId, documentId, revisionId, kbId, content, sectionPath, pageNo, parentChunkId,
                strategyVersion, embeddingVersion, ordinal, path, pathScore, pathRank, fusedScore, rerankScore,
                finalRank, exact, title);
    }

    public Candidate withContent(String newContent) {
        return new Candidate(chunkId, documentId, revisionId, kbId, newContent, sectionPath, pageNo, parentChunkId,
                strategyVersion, embeddingVersion, ordinal, path, pathScore, pathRank, fusedScore, rerankScore,
                finalRank, exactMatch, title);
    }

    public Candidate withTitle(String newTitle) {
        return new Candidate(chunkId, documentId, revisionId, kbId, content, sectionPath, pageNo, parentChunkId,
                strategyVersion, embeddingVersion, ordinal, path, pathScore, pathRank, fusedScore, rerankScore,
                finalRank, exactMatch, newTitle);
    }

    public double sortScore() {
        if (rerankScore != null) {
            return rerankScore;
        }
        return fusedScore;
    }
}
