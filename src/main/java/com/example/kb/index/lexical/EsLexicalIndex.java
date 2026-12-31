package com.example.kb.index.lexical;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.Hashing;
import com.example.kb.common.Ids;
import com.example.kb.common.Json;
import com.example.kb.common.KbException;
import com.example.kb.common.Masking;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.AclEntry;
import com.example.kb.index.IndexEntry;
import com.example.kb.index.SearchHit;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 基于 REST API 的 Elasticsearch BM25 适配器。装了 IK 插件时索引用 IK 分词器（ik_max_word）创建；
 * 否则退回标准分词器，保证没有 IK 的本地集群也能用。
 */
@Component
public class EsLexicalIndex implements LexicalIndex {

    private static final Logger log = LoggerFactory.getLogger(EsLexicalIndex.class);

    private final KbProperties props;
    private final HttpClient http;
    private final String baseUrl;
    /** 连接失败后短时间快速失败，避免降级路径每次查询都白白等超时 */
    private volatile long failFastUntil = 0L;

    public EsLexicalIndex(KbProperties props) {
        this.props = props;
        this.baseUrl = props.getStore().getEsUrl() == null ? "http://localhost:9200" : props.getStore().getEsUrl().replaceAll("/+$", "");
        this.http = HttpClient.newBuilder().connectTimeout(props.getStore().getConnectTimeout()).build();
    }

    public static String indexName(String kbId, String snapshotId) {
        if (!Ids.isSafeId(kbId) || !Ids.isSafeId(snapshotId)) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "非法索引标识");
        }
        return kbId + "_" + snapshotId;
    }

    public static String aliasName(String kbId) {
        if (!Ids.isSafeId(kbId)) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "非法知识空间标识");
        }
        return "kb_" + kbId + "_active";
    }

    @Override
    public void createSnapshotIndex(String kbId, String snapshotId, List<IndexEntry> entries) {
        String index = indexName(kbId, snapshotId);
        try {
            request("DELETE", "/" + index, null, true, 200, 404);
        } catch (Exception ignored) {
            // 重建前先尽力删掉旧索引
        }
        boolean ikAvailable = true;
        try {
            request("PUT", "/" + index, createBody(true), false, 200, 201);
        } catch (KbException e) {
            log.info("IK analyzer unavailable on ES, falling back to standard analyzer: {}", Masking.mask(e.getMessage()));
            ikAvailable = false;
            request("PUT", "/" + index, createBody(false), false, 200, 201);
        }
        indexEntries(kbId, snapshotId, entries);
        log.info("lexical index created index={} ik={} entries={}", index, ikAvailable, entries == null ? 0 : entries.size());
    }

    private Map<String, Object> createBody(boolean ik) {
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("number_of_shards", 1);
        settings.put("number_of_replicas", 0);
        String contentAnalyzer;
        if (ik) {
            Map<String, Object> analyzer = new LinkedHashMap<>();
            analyzer.put("type", "custom");
            analyzer.put("tokenizer", "ik_max_word");
            settings.put("analysis", Map.of("analyzer", Map.of("kb_analyzer", analyzer)));
            contentAnalyzer = "kb_analyzer";
        } else {
            contentAnalyzer = "standard";
        }
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("chunk_id", Map.of("type", "keyword"));
        properties.put("revision_id", Map.of("type", "keyword"));
        properties.put("document_id", Map.of("type", "keyword"));
        properties.put("kb_id", Map.of("type", "keyword"));
        properties.put("ordinal", Map.of("type", "integer"));
        properties.put("content", Map.of("type", "text", "analyzer", contentAnalyzer));
        properties.put("section_path", Map.of("type", "text", "analyzer", contentAnalyzer));
        properties.put("page_no", Map.of("type", "integer"));
        properties.put("parent_chunk_id", Map.of("type", "keyword"));
        properties.put("doc_version", Map.of("type", "integer"));
        properties.put("strategy_version", Map.of("type", "keyword"));
        properties.put("embedding_version", Map.of("type", "keyword"));
        properties.put("acl_principals", Map.of("type", "keyword"));
        properties.put("tags", Map.of("type", "keyword"));
        properties.put("updated_at", Map.of("type", "date"));
        return Map.of("settings", settings, "mappings", Map.of("properties", properties));
    }

    @Override
    public void indexEntries(String kbId, String snapshotId, List<IndexEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return;
        }
        String index = indexName(kbId, snapshotId);
        StringBuilder ndjson = new StringBuilder();
        for (IndexEntry e : entries) {
            var c = e.chunk();
            ndjson.append(Json.toJson(Map.of("index", Map.of("_index", index, "_id", c.id())))).append('\n');
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("chunk_id", c.id());
            doc.put("revision_id", c.revisionId());
            doc.put("document_id", c.documentId());
            doc.put("kb_id", c.kbId());
            doc.put("ordinal", c.ordinal());
            doc.put("content", c.content());
            doc.put("section_path", c.sectionPath());
            doc.put("page_no", c.pageNo());
            doc.put("parent_chunk_id", c.parentChunkId());
            doc.put("doc_version", c.docVersion());
            doc.put("strategy_version", c.strategyVersion());
            doc.put("embedding_version", c.embeddingVersion());
            List<String> principals = new ArrayList<>();
            if (c.acl() != null) {
                for (AclEntry a : c.acl()) {
                    principals.add(a.principalKey());
                }
            }
            doc.put("acl_principals", principals);
            doc.put("tags", e.tags() == null ? List.of() : e.tags());
            doc.put("updated_at", (e.updatedAt() == null ? Instant.now() : e.updatedAt()).toString());
            ndjson.append(Json.toJson(doc)).append('\n');
        }
        String resp = requestRaw("POST", "/_bulk?refresh=true", ndjson.toString(), "application/x-ndjson", 200);
        Map<String, Object> parsed = Json.toMap(resp);
        if (Boolean.TRUE.equals(parsed.get("errors"))) {
            throw new KbException(ErrorCode.INDEX_UNAVAILABLE, "Elasticsearch bulk indexing reported errors");
        }
    }

    @Override
    public void deleteByDocument(String kbId, String snapshotId, String documentId) {
        String index = indexName(kbId, snapshotId);
        request("POST", "/" + index + "/_delete_by_query?refresh=true&conflicts=proceed",
                Map.of("query", Map.of("term", Map.of("document_id", documentId))), true, 200, 404);
    }

    @Override
    public int deleteByDocumentAllSnapshots(String kbId, String documentId) {
        if (!Ids.isSafeId(kbId)) {
            return 0;
        }
        int count = 0;
        for (String index : listIndices(kbId + "_*")) {
            try {
                request("POST", "/" + index + "/_delete_by_query?refresh=true&conflicts=proceed",
                        Map.of("query", Map.of("term", Map.of("document_id", documentId))), true, 200, 404);
                count++;
            } catch (Exception e) {
                log.warn("delete_by_query failed index={} error={}", index, Masking.mask(e.getMessage()));
            }
        }
        return count;
    }

    @Override
    public void updateAcl(String kbId, String snapshotId, String documentId, List<String> principalKeys, String aclJson) {
        String index = indexName(kbId, snapshotId);
        Map<String, Object> script = Map.of(
                "source", "ctx._source.acl_principals = params.principals; ctx._source.acl = params.acl;",
                "lang", "painless",
                "params", Map.of("principals", principalKeys == null ? List.of() : principalKeys, "acl", aclJson == null ? "[]" : aclJson));
        request("POST", "/" + index + "/_update_by_query?refresh=true&conflicts=proceed",
                Map.of("query", Map.of("term", Map.of("document_id", documentId)), "script", script), true, 200, 404);
    }

    @Override
    public List<SearchHit> search(String kbId, String query, List<String> principalKeys, Map<String, Object> filters, int topK) {
        String snapshotId = resolveActiveSnapshot(kbId);
        if (snapshotId == null) {
            return List.of();
        }
        return searchSnapshot(kbId, snapshotId, query, principalKeys, filters, topK);
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<SearchHit> searchSnapshot(String kbId, String snapshotId, String query, List<String> principalKeys,
                                          Map<String, Object> filters, int topK) {
        String alias = indexName(kbId, snapshotId);
        if (principalKeys == null || principalKeys.isEmpty()) {
            return List.of();
        }
        if (System.currentTimeMillis() < failFastUntil) {
            throw new KbException(ErrorCode.INDEX_UNAVAILABLE, "Elasticsearch 暂不可用（快速失败）");
        }
        String body = Json.toJson(buildSearchBody(query, principalKeys, filters, topK));
        String resp = requestRaw("POST", "/" + alias + "/_search", body, "application/json", 200);
        Map<String, Object> parsed = Json.toMap(resp);
        Object hitsObj = parsed.get("hits");
        List<SearchHit> out = new ArrayList<>();
        if (hitsObj instanceof Map<?, ?> hitsMap) {
            Object arr = hitsMap.get("hits");
            if (arr instanceof List<?> list) {
                for (Object o : list) {
                    Map<String, Object> hit = (Map<String, Object>) o;
                    Map<String, Object> src = (Map<String, Object>) hit.get("_source");
                    double score = hit.get("_score") instanceof Number n ? n.doubleValue() : 0.0;
                    out.add(new SearchHit(str(src.get("chunk_id")), str(src.get("document_id")), str(src.get("revision_id")),
                            str(src.get("content")), str(src.get("section_path")),
                            src.get("page_no") instanceof Number pn ? pn.intValue() : null,
                            str(src.get("parent_chunk_id")), score, str(src.get("strategy_version")),
                            str(src.get("embedding_version")),
                            src.get("ordinal") instanceof Number on ? on.intValue() : 0));
                }
            }
        }
        return out;
    }

    /**
     * 构建 BM25 查询请求。should 子句必须是独立的查询对象列表
     * （{@code [{"match_phrase": ...}, {"match": ...}]}）；把两个 key 放进同一个对象里，
     * ES 会报 parsing_exception "[match_phrase] malformed query" 拒绝查询。
     */
    static Map<String, Object> buildSearchBody(String query, List<String> principalKeys,
                                               Map<String, Object> filters, int topK) {
        List<Object> shouldClauses = new ArrayList<>();
        shouldClauses.add(Map.of("match_phrase", Map.of("content", Map.of("query", query, "boost", 4.0))));
        shouldClauses.add(Map.of("match", Map.of("content", Map.of("query", query, "operator", "or"))));
        Map<String, Object> bool = new LinkedHashMap<>();
        bool.put("must", List.of(Map.of("bool", Map.of("should", shouldClauses, "minimum_should_match", 1))));
        List<Object> filter = new ArrayList<>();
        filter.add(Map.of("terms", Map.of("acl_principals", principalKeys)));
        if (filters != null) {
            if (filters.get("docId") != null) {
                filter.add(Map.of("term", Map.of("document_id", String.valueOf(filters.get("docId")))));
            }
            if (filters.get("version") != null) {
                filter.add(Map.of("term", Map.of("doc_version", filters.get("version"))));
            }
            if (filters.get("strategyVersion") != null) {
                filter.add(Map.of("term", Map.of("strategy_version", String.valueOf(filters.get("strategyVersion")))));
            }
            if (filters.get("tags") != null) {
                filter.add(Map.of("term", Map.of("tags", String.valueOf(filters.get("tags")))));
            }
            Map<String, Object> range = new LinkedHashMap<>();
            if (filters.get("updatedAfter") != null) {
                range.put("gte", String.valueOf(filters.get("updatedAfter")));
            }
            if (filters.get("updatedBefore") != null) {
                range.put("lte", String.valueOf(filters.get("updatedBefore")));
            }
            if (!range.isEmpty()) {
                filter.add(Map.of("range", Map.of("updated_at", range)));
            }
        }
        bool.put("filter", filter);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", Math.max(1, topK));
        body.put("_source", List.of("chunk_id", "revision_id", "document_id", "content", "section_path", "page_no",
                "parent_chunk_id", "strategy_version", "embedding_version", "ordinal"));
        body.put("query", Map.of("bool", bool));
        return body;
    }

    @Override
    public int countByDocument(String kbId, String snapshotId, String documentId) {
        String index = indexName(kbId, snapshotId);
        String resp = requestRaw("POST", "/" + index + "/_count", Json.toJson(Map.of("query", Map.of("term", Map.of("document_id", documentId)))), "application/json", 200);
        Object count = Json.toMap(resp).get("count");
        return count instanceof Number n ? n.intValue() : 0;
    }

    @Override
    @SuppressWarnings("unchecked")
    public String checksumByDocument(String kbId, String snapshotId, String documentId) {
        String index = indexName(kbId, snapshotId);
        Map<String, Object> body = Map.of("size", 10000,
                "query", Map.of("term", Map.of("document_id", documentId)),
                "_source", List.of("chunk_id", "content"));
        String resp;
        try {
            resp = requestRaw("POST", "/" + index + "/_search", Json.toJson(body), "application/json", 200);
        } catch (KbException e) {
            return "";
        }
        List<String[]> pairs = new ArrayList<>();
        Map<String, Object> parsed = Json.toMap(resp);
        Object hitsObj = parsed.get("hits");
        if (hitsObj instanceof Map<?, ?> hitsMap && hitsMap.get("hits") instanceof List<?> list) {
            for (Object o : list) {
                Map<String, Object> hit = (Map<String, Object>) o;
                Map<String, Object> src = (Map<String, Object>) hit.get("_source");
                pairs.add(new String[]{str(src.get("chunk_id")), str(src.get("content"))});
            }
        }
        pairs.sort(Comparator.comparing(a -> a[0]));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pairs.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(pairs.get(i)[0]).append(':').append(Hashing.md5Hex(pairs.get(i)[1] == null ? "" : pairs.get(i)[1]));
        }
        return Hashing.md5Hex(sb.toString());
    }

    @Override
    public void dropSnapshotIndex(String kbId, String snapshotId) {
        try {
            request("DELETE", "/" + indexName(kbId, snapshotId), null, true, 200, 404);
        } catch (Exception e) {
            log.warn("drop lexical index failed: {}", Masking.mask(e.getMessage()));
        }
    }

    @Override
    public boolean indexExists(String kbId, String snapshotId) {
        try {
            request("HEAD", "/" + indexName(kbId, snapshotId), null, true, 200);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public String resolveActiveSnapshot(String kbId) {
        try {
            String resp = requestRaw("GET", "/_alias/" + aliasName(kbId), null, "application/json", 200);
            Map<String, Object> map = Json.toMap(resp);
            for (String index : map.keySet()) {
                String prefix = kbId + "_";
                if (index.startsWith(prefix)) {
                    return index.substring(prefix.length());
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    @Override
    public void setAlias(String kbId, String snapshotId) {
        String alias = aliasName(kbId);
        String target = indexName(kbId, snapshotId);
        List<Object> actions = new ArrayList<>();
        try {
            String resp = requestRaw("GET", "/_alias/" + alias, null, "application/json", 200);
            for (String oldIndex : Json.toMap(resp).keySet()) {
                if (!oldIndex.equals(target) && Ids.isSafeId(oldIndex)) {
                    actions.add(Map.of("remove", Map.of("index", oldIndex, "alias", alias)));
                }
            }
        } catch (Exception ignored) {
            // 别名还不存在
        }
        actions.add(Map.of("add", Map.of("index", target, "alias", alias)));
        request("POST", "/_aliases", Map.of("actions", actions), false, 200);
    }

    @Override
    public boolean healthy() {
        try {
            requestRaw("GET", "/", null, "application/json", 200);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private List<String> listIndices(String pattern) {
        try {
            String resp = requestRaw("GET", "/_cat/indices/" + pattern + "?format=json&h=index", null, "application/json", 200);
            List<String> out = new ArrayList<>();
            if (Json.toList(resp) instanceof List<?> list) {
                for (Object o : list) {
                    if (o instanceof Map<?, ?> m && m.get("index") != null) {
                        String name = String.valueOf(m.get("index"));
                        if (Ids.isSafeId(name)) {
                            out.add(name);
                        }
                    }
                }
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    private void request(String method, String path, Object body, boolean allow404, int... expected) {
        String bodyStr = body == null ? null : (body instanceof String s ? s : Json.toJson(body));
        requestRaw(method, path, bodyStr, "application/json", allow404 ? append(expected, 404) : expected);
    }

    private static int[] append(int[] arr, int extra) {
        int[] out = new int[arr.length + 1];
        System.arraycopy(arr, 0, out, 0, arr.length);
        out[arr.length] = extra;
        return out;
    }

    private String requestRaw(String method, String path, String body, String contentType, int... expected) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(props.getStore().getRequestTimeout() == null ? Duration.ofSeconds(5) : props.getStore().getRequestTimeout())
                    .header("Content-Type", contentType);
            String user = props.getStore().getEsUsername();
            if (user != null && !user.isBlank()) {
                String token = Base64.getEncoder().encodeToString((user + ":" + (props.getStore().getEsPassword() == null ? "" : props.getStore().getEsPassword())).getBytes(StandardCharsets.UTF_8));
                builder.header("Authorization", "Basic " + token);
            }
            HttpRequest.BodyPublisher publisher = body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body);
            builder.method(method, publisher);
            HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            boolean ok = false;
            for (int e : expected) {
                if (response.statusCode() == e) {
                    ok = true;
                    break;
                }
            }
            if (!ok) {
                failFastUntil = System.currentTimeMillis() + 10_000L;
                throw new KbException(ErrorCode.INDEX_UNAVAILABLE, "Elasticsearch " + method + " " + path + " -> HTTP " + response.statusCode() + ": " + Masking.mask(com.example.kb.common.TextUtil.truncate(response.body(), 200)));
            }
            failFastUntil = 0L;
            return response.body();
        } catch (KbException e) {
            throw e;
        } catch (Exception e) {
            failFastUntil = System.currentTimeMillis() + 10_000L;
            String reason = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
            throw new KbException(ErrorCode.INDEX_UNAVAILABLE, "Elasticsearch 不可用: " + Masking.mask(reason), e);
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    @SuppressWarnings("unused")
    private static Optional<String> opt(Object o) {
        return o == null ? Optional.empty() : Optional.of(String.valueOf(o));
    }
}
