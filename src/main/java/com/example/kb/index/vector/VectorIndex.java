package com.example.kb.index.vector;

import com.example.kb.index.IndexEntry;
import com.example.kb.index.SearchHit;
import java.util.List;
import java.util.Map;

/**
 * I-01 / I-10 向量索引抽象。快照表名为 {kb_id}_{snapshot_id}；
 * 查询只读通过 index_alias（VECTOR）解析出的 kb_{kb_id}_active 别名。
 */
public interface VectorIndex {

    void createSnapshotIndex(String kbId, String snapshotId, List<IndexEntry> entries, int dimensions);

    void upsertEntries(String kbId, String snapshotId, List<IndexEntry> entries);

    void deleteByDocument(String kbId, String snapshotId, String documentId);

    int deleteByDocumentAllSnapshots(String kbId, String documentId);

    void updateAcl(String kbId, String snapshotId, String documentId, List<String> principalKeys, String aclJson);

    List<SearchHit> search(String kbId, float[] queryVector, List<String> principalKeys, Map<String, Object> filters, int topK);

    /** 直接搜索指定快照表（灰度路由 / 双跑影子查询）。 */
    List<SearchHit> searchSnapshot(String kbId, String snapshotId, float[] queryVector, List<String> principalKeys,
                                   Map<String, Object> filters, int topK);

    int countByDocument(String kbId, String snapshotId, String documentId);

    String checksumByDocument(String kbId, String snapshotId, String documentId);

    void dropSnapshotIndex(String kbId, String snapshotId);

    boolean indexExists(String kbId, String snapshotId);

    /** 快照索引中存在的不同 embedding 版本（I-06 查询前校验）。 */
    java.util.Set<String> embeddingVersions(String kbId, String snapshotId);

    /** 快照的 embedding 向量列维度；索引/表不存在时返回 null。 */
    Integer embeddingDimensions(String kbId, String snapshotId);

    /** 通过 index_alias（VECTOR）解析 kb_{kb_id}_active 对应的活跃快照 id。 */
    String resolveActiveSnapshot(String kbId);

    boolean healthy();
}
