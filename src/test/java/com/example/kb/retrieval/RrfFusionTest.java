package com.example.kb.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import org.junit.jupiter.api.Test;

/** R-04：RRF 只用排名，贡献为 1/(k+rank)，k 默认 60。 */
class RrfFusionTest {

    @Test
    void contributionFollowsReciprocalRankFormula() {
        assertThat(RrfFusion.contribution(1, 60)).isCloseTo(1.0 / 61, within(1e-12));
        assertThat(RrfFusion.contribution(3, 60)).isCloseTo(1.0 / 63, within(1e-12));
        assertThat(RrfFusion.DEFAULT_K).isEqualTo(60);
    }

    @Test
    void fusesByRankAndBreaksTiesByBestRank() {
        Candidate a1 = candidate("a", 0.99);
        Candidate b1 = candidate("b", 0.10);
        Candidate b2 = candidate("b", 0.80);
        Candidate c2 = candidate("c", 0.70);

        List<Candidate> fused = RrfFusion.fuse(List.of(List.of(a1, b1), List.of(b2, c2)), 60);

        assertThat(fused).extracting(Candidate::chunkId).containsExactly("b", "a", "c");
        // b 分别排在第 2 和第 1 名：1/62 + 1/61
        assertThat(fused.get(0).fusedScore()).isCloseTo(1.0 / 62 + 1.0 / 61, within(1e-12));
        assertThat(fused.get(1).fusedScore()).isCloseTo(1.0 / 61, within(1e-12));
    }

    @Test
    void ignoresRawScoresAndMissingLists() {
        // 第二个列表原始分高得多但排名靠后：按排名决定
        List<Candidate> fused = RrfFusion.fuse(java.util.Arrays.asList(
                List.of(candidate("x", 0.01), candidate("y", 0.02)),
                null,
                List.of(candidate("y", 0.99))), 60);
        assertThat(fused).extracting(Candidate::chunkId).containsExactly("y", "x");
    }

    @Test
    void emptyInputProducesEmptyResult() {
        assertThat(RrfFusion.fuse(List.of(), 60)).isEmpty();
        assertThat(RrfFusion.fuse(List.of(List.of(), List.of()), 0)).isEmpty();
    }

    private static Candidate candidate(String id, double score) {
        return new Candidate(id, "doc-" + id, "rev-" + id, "kb", "content " + id, "section", 1, null, "v1",
                "embed@1", 0, "dense", score, 1, 0.0, null, null, false, "title");
    }
}
