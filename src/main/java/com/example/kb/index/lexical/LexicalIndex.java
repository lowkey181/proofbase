package com.example.kb.index.lexical;

import com.example.kb.index.IndexEntry;
import com.example.kb.index.SearchHit;
import java.util.List;
import java.util.Map;

/** I-02 / I-10 词法（BM25）索引抽象。快照索引名为 {kb_id}_{snapshot_id}。 */
public interface LexicalIndex {

    void createSnapshotIndex(String kbId, String snapshotId, List<IndexEntry> entries);

    void indexEntries(String kbId, String snapshotId, List<IndexEntry> entries);

    void deleteByDocument(String kbId, String snapshotId, String documentId);

    int deleteByDocumentAllSnapshots(String kbId, String documentId);

    void updateAcl(String kbId, String snapshotId, String documentId, List<String> principalKeys, String aclJson);

    List<SearchHit> search(String kbId, String query, List<String> principalKeys, Map<String, Object> filters, int topK);

    /** 搜索指定快照索引（用于灰度路由和双跑影子查询）。 */
    List<SearchHit> searchSnapshot(String kbId, String snapshotId, String query, List<String> principalKeys,
                                   Map<String, Object> filters, int topK);

    int countByDocument(String kbId, String snapshotId, String documentId);

    String checksumByDocument(String kbId, String snapshotId, String documentId);

    void dropSnapshotIndex(String kbId, String snapshotId);

    boolean indexExists(String kbId, String snapshotId);

    String resolveActiveSnapshot(String kbId);

    void setAlias(String kbId, String snapshotId);

    boolean healthy();
}
