package com.example.kb.retrieval;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.config.KbProperties;
import com.example.kb.index.SearchHit;
import com.example.kb.index.vector.VectorIndex;
import com.example.kb.observability.MetricsService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Component;

/**
 * R-03 基于 pgvector 的稠密召回路径。I-06：查询前先比较配置的 embedding 版本与
 * 快照索引里存的版本；不一致时要么拒绝服务（strict-model-check），
 * 要么让这条路径失败，检索降级到 BM25 并上报告警指标。
 */
@Component
public class DenseRecallPath {

    private final VectorIndex vectorIndex;
    private final EmbeddingModel embeddingModel;
    private final KbProperties props;
    private final MetricsService metrics;

    public DenseRecallPath(VectorIndex vectorIndex, EmbeddingModel embeddingModel, KbProperties props, MetricsService metrics) {
        this.vectorIndex = vectorIndex;
        this.embeddingModel = embeddingModel;
        this.props = props;
        this.metrics = metrics;
    }

    public List<Candidate> recall(String kbId, String snapshotId, String queryText, List<String> principalKeys,
                                  Map<String, Object> filters, int topK) {
        KbProperties.ModelProps emb = props.model("embedding");
        String expected = emb.versionTag();
        Set<String> versions = vectorIndex.embeddingVersions(kbId, snapshotId);
        for (String v : versions) {
            if (!expected.equals(v)) {
                metrics.increment("embedding_version_mismatch");
                if (props.getRetrieval().isStrictModelCheck()) {
                    throw new KbException(ErrorCode.INDEX_MODEL_MISMATCH);
                }
                throw new IllegalStateException("索引 Embedding 版本不匹配: index=" + v + " configured=" + expected);
            }
        }
        Integer indexDims = vectorIndex.embeddingDimensions(kbId, snapshotId);
        int configuredDims = emb.getDimensions();
        if (indexDims != null && configuredDims > 0 && indexDims != configuredDims) {
            metrics.increment("embedding_dimension_mismatch");
            String message = "索引向量维度不匹配: index=" + indexDims + " configured=" + configuredDims
                    + "，请使用当前 embedding 配置重新构建并发布快照";
            if (props.getRetrieval().isStrictModelCheck()) {
                throw new KbException(ErrorCode.INDEX_MODEL_MISMATCH, message);
            }
            throw new IllegalStateException(message);
        }
        float[] queryVector = embeddingModel.embed(queryText);
        if (queryVector != null && indexDims != null && queryVector.length != indexDims) {
            metrics.increment("embedding_dimension_mismatch");
            String message = "索引向量维度不匹配: index=" + indexDims + " query=" + queryVector.length
                    + "，请使用当前 embedding 配置重新构建并发布快照";
            if (props.getRetrieval().isStrictModelCheck()) {
                throw new KbException(ErrorCode.INDEX_MODEL_MISMATCH, message);
            }
            throw new IllegalStateException(message);
        }
        List<SearchHit> hits = vectorIndex.searchSnapshot(kbId, snapshotId, queryVector, principalKeys, filters, topK);
        List<Candidate> out = new ArrayList<>();
        int rank = 0;
        for (SearchHit hit : hits) {
            if (hit.embeddingVersion() != null && !expected.equals(hit.embeddingVersion())) {
                metrics.increment("embedding_version_mismatch");
                if (props.getRetrieval().isStrictModelCheck()) {
                    throw new KbException(ErrorCode.INDEX_MODEL_MISMATCH);
                }
                throw new IllegalStateException("索引 Embedding 版本不匹配: index=" + hit.embeddingVersion() + " configured=" + expected);
            }
            out.add(Candidate.fromHit(hit, kbId, "dense", ++rank));
        }
        return out;
    }
}
