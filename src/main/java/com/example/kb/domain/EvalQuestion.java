package com.example.kb.domain;

import java.util.List;

/** 评测问题；kbId == null 表示只读的全局语料库问题（不会混进某个知识库的运行里）。 */
public record EvalQuestion(String id, String version, String query, List<String> expectedChunkIds,
                           List<String> expectedDocIds, String expectedSnippet, String category, String note,
                           String kbId) {
    public EvalQuestion(String id, String version, String query, List<String> expectedChunkIds,
                        List<String> expectedDocIds, String expectedSnippet, String category, String note) {
        this(id, version, query, expectedChunkIds, expectedDocIds, expectedSnippet, category, note, null);
    }
}
