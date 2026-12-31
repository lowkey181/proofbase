package com.example.kb.retrieval;

import com.example.kb.index.SearchHit;
import com.example.kb.index.lexical.LexicalIndex;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** R-03 基于 Elasticsearch 的 BM25 召回路径；精确编码/ID 依赖这条路径（规范硬性约束）。 */
@Component
public class Bm25RecallPath {

    private final LexicalIndex lexical;

    public Bm25RecallPath(LexicalIndex lexical) {
        this.lexical = lexical;
    }

    public List<Candidate> recall(String kbId, String snapshotId, String query, List<String> principalKeys,
                                  Map<String, Object> filters, int topK) {
        List<SearchHit> hits = lexical.searchSnapshot(kbId, snapshotId, query, principalKeys, filters, topK);
        List<Candidate> out = new ArrayList<>();
        int rank = 0;
        for (SearchHit hit : hits) {
            out.add(Candidate.fromHit(hit, kbId, "bm25", ++rank));
        }
        return out;
    }
}
