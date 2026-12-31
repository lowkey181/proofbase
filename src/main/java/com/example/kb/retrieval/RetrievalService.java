package com.example.kb.retrieval;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.Hashing;
import com.example.kb.common.Json;
import com.example.kb.common.KbException;
import com.example.kb.common.TraceContext;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.Intent;
import com.example.kb.domain.Kb;
import com.example.kb.domain.Snapshot;
import com.example.kb.index.vector.PgVectorIndex;
import com.example.kb.observability.MetricsService;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.index.SnapshotIndexer;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.release.DeploymentService;
import com.example.kb.security.AclEvaluator;
import com.example.kb.security.AclService;
import com.example.kb.security.FilterValueCoercer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Service;

/**
 * R-01..R-13 检索编排：预处理 -> 可选改写/HyDE -> BM25/稠密/图谱三路并行召回
 * （每路有超时和降级）-> 精确匹配提权 -> RRF 融合 -> 重排 -> 上下文组装 -> trace 和缓存。
 * ACL 和元数据过滤在召回前下推到各存储（S-02 / H-03）。
 */
@Service
public class RetrievalService {

    private final KbProperties props;
    private final AclService aclService;
    private final CatalogRepository catalog;
    private final ContentRepository content;
    private final DeploymentService deploymentService;
    private final QueryPreprocessor preprocessor;
    private final QueryRewriter rewriter;
    private final QueryCache cache;
    private final Bm25RecallPath bm25Path;
    private final DenseRecallPath densePath;
    private final GraphRecallPath graphPath;
    private final RerankerService reranker;
    private final ContextAssembler assembler;
    private final FilterValueCoercer coercer;
    private final MetricsService metrics;
    private final TraceService traceService;
    private final BuildRepository builds;
    private final SnapshotIndexer snapshotIndexer;
    private final ExecutorService executor;

    public RetrievalService(KbProperties props, AclService aclService, CatalogRepository catalog, ContentRepository content,
                            DeploymentService deploymentService, QueryPreprocessor preprocessor, QueryRewriter rewriter,
                            QueryCache cache, Bm25RecallPath bm25Path, DenseRecallPath densePath, GraphRecallPath graphPath,
                            RerankerService reranker, ContextAssembler assembler, FilterValueCoercer coercer,
                            MetricsService metrics, TraceService traceService, BuildRepository builds,
                            SnapshotIndexer snapshotIndexer, ExecutorService executor) {
        this.props = props;
        this.aclService = aclService;
        this.catalog = catalog;
        this.content = content;
        this.deploymentService = deploymentService;
        this.preprocessor = preprocessor;
        this.rewriter = rewriter;
        this.cache = cache;
        this.bm25Path = bm25Path;
        this.densePath = densePath;
        this.graphPath = graphPath;
        this.reranker = reranker;
        this.assembler = assembler;
        this.coercer = coercer;
        this.metrics = metrics;
        this.traceService = traceService;
        this.builds = builds;
        this.snapshotIndexer = snapshotIndexer;
        this.executor = executor;
    }

    private record PathResult(String path, List<Candidate> candidates, long durationMs, boolean failed, String error) {
    }

    private record RecallFuture(String path, String query, CompletableFuture<PathResult> future) {
    }

    private record KbRetrieval(String kbId, List<Candidate> candidates, List<Map<String, Object>> stages,
                               List<String> failedPaths, boolean degraded, boolean exactMatch, Map<String, Object> routing,
                               String retrievalQuery, List<String> modelNames) {
    }

    public SearchOutcome search(String kbId, String query, Map<String, Object> rawFilters, Integer topK, Actor actor) {
        return search(kbId, query, rawFilters, topK, actor, null, List.of());
    }

    /**
     * 支持多轮的检索入口。历史只用于上下文改写和加载锚点；
     * 无状态调用方（搜索接口、评测）仍走上面 5 个参数的重载。
     */
    public SearchOutcome search(String kbId, String query, Map<String, Object> rawFilters, Integer topK, Actor actor,
                                String conversationHistory, List<String> anchorChunkIds) {
        long start = System.nanoTime();
        if (query == null || query.isBlank()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "query 不能为空");
        }
        if (query.length() > props.getRetrieval().getMaxQueryLength()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "query 过长");
        }
        String originalQuery = query.trim();
        QueryPreprocessor.PreprocessResult pre = preprocessor.preprocess(originalQuery);
        Map<String, Object> coerced = coercer.coerceFilters(rawFilters);
        String requestedKb = kbId;
        if (requestedKb == null && coerced.get("kbId") instanceof String fk && !fk.isBlank()) {
            requestedKb = fk;
        }
        Map<String, Object> storeFilters = new LinkedHashMap<>(coerced);
        storeFilters.remove("kbId");
        String filterDigest = FilterValueCoercer.digest(storeFilters);
        List<String> principals = AclEvaluator.principalKeys(actor);
        String actorDigest = Hashing.shortHash(String.join(",", principals.stream().sorted().toList()));
        int finalK = topK == null ? props.getRetrieval().getFinalTopK() : Math.max(1, Math.min(50, topK));
        String traceId = TraceContext.traceId();
        String historyText = conversationHistory == null ? "" : conversationHistory;
        List<String> anchors = normalizeAnchorIds(anchorChunkIds);

        List<String> kbScope = new ArrayList<>();
        if (requestedKb != null) {
            aclService.requireReadKb(requestedKb, actor);
            kbScope.add(requestedKb);
        } else {
            for (Kb kb : catalog.listKbs()) {
                if (aclService.canRead(kb, null, actor)) {
                    kbScope.add(kb.id());
                }
            }
        }
        if (kbScope.isEmpty()) {
            SearchOutcome empty = new SearchOutcome(traceId, requestedKb, originalQuery, pre.intent().name(), false, false,
                    List.of(), List.of(), List.of(), List.of(), List.of(), Map.of(), 0, pre.normalizedQuery(),
                    List.of(), elapsedMs(start), false);
            traceService.saveRetrieval(empty, actor.userId());
            return empty;
        }
        String cacheKb = requestedKb != null ? requestedKb : null;
        String cacheKey = null;
        String deploymentKey = "none";
        if (cacheKb != null) {
            deploymentKey = deploymentService.activeVersionKey(cacheKb);
            String historyDigest = historyText.isBlank() ? "nohist" : Hashing.shortHash(historyText);
            String anchorDigest = anchors.isEmpty() ? "noanchor" : Hashing.shortHash(String.join(",", anchors));
            cacheKey = QueryCache.queryKey(cacheKb, deploymentKey, filterDigest, actorDigest,
                    pre.normalizedQuery() + "|" + finalK + "|" + historyDigest + "|" + anchorDigest, finalK);
            var cached = cache.get(cacheKey);
            if (cached.isPresent()) {
                try {
                    SearchOutcome hit = Json.fromJson(cached.get(), SearchOutcome.class);
                    if (hit != null) {
                        // 缓存里带着写入那次请求的 traceId；这里换成当前请求的 traceId，
                        // 并补写一条 trace，保证 query_log / trace 回放完整。
                        SearchOutcome current = hit.withTraceId(traceId).withCached(true);
                        traceService.saveRetrieval(current, actor.userId());
                        return current;
                    }
                } catch (Exception ignored) {
                    // 缓存条目损坏 -> 重新计算
                }
            }
        }

        QueryRewriter.RewriteResult rewrite = rewriter.apply(pre.normalizedQuery(), historyText);
        // 只在后续轮次（检测到上下文改写）或显式修复调用（没有历史但传了锚点）时挂锚点。
        // 独立的后续问题不能继承上一轮的引用。
        List<String> effectiveAnchors = rewrite.contextUsed() || (historyText.isBlank() && !anchors.isEmpty())
                ? anchors : List.of();
        List<KbRetrieval> perKb = new ArrayList<>();
        for (String scopeKb : kbScope) {
            perKb.add(retrieveSingle(scopeKb, originalQuery, pre, rewrite, storeFilters, principals, finalK, actor, null,
                    effectiveAnchors));
        }
        List<Candidate> merged = new ArrayList<>();
        List<Map<String, Object>> stages = new ArrayList<>();
        Set<String> failedPaths = new LinkedHashSet<>();
        boolean degraded = false;
        boolean exact = false;
        Set<String> modelNames = new LinkedHashSet<>();
        Map<String, Object> routing = new LinkedHashMap<>();
        String retrievalQuery = rewrite.retrievalQuery();
        for (KbRetrieval r : perKb) {
            merged.addAll(r.candidates());
            if (perKb.size() == 1) {
                stages.addAll(r.stages());
                routing = r.routing();
            } else {
                for (Map<String, Object> st : r.stages()) {
                    Map<String, Object> copy = new LinkedHashMap<>(st);
                    copy.put("kbId", r.kbId());
                    stages.add(copy);
                }
                routing.put(r.kbId(), r.routing());
            }
            failedPaths.addAll(r.failedPaths());
            degraded = degraded || r.degraded();
            exact = exact || r.exactMatch();
            modelNames.addAll(r.modelNames());
            if (r.retrievalQuery() != null) {
                retrievalQuery = r.retrievalQuery();
            }
        }
        merged.sort((a, b) -> {
            if (a.exactMatch() != b.exactMatch()) {
                return a.exactMatch() ? -1 : 1;
            }
            int cmp = Double.compare(b.sortScore(), a.sortScore());
            if (cmp != 0) {
                return cmp;
            }
            return Double.compare(b.fusedScore(), a.fusedScore());
        });
        if (merged.size() > finalK) {
            merged = new ArrayList<>(merged.subList(0, finalK));
        }
        long assembleStart = System.nanoTime();
        int budgetTokens = Math.max(200, props.getSecurity().getPromptMaxChars() / 2);
        ContextAssembler.AssemblyResult assembly = assembler.assemble(requestedKb == null ? "multi" : requestedKb,
                merged, finalK, budgetTokens);
        Map<String, Object> assembleStage = new LinkedHashMap<>();
        assembleStage.put("stage", "assemble");
        assembleStage.put("inputCount", merged.size());
        assembleStage.put("outputCount", assembly.items().size());
        assembleStage.put("dropped", assembly.dropped().size());
        assembleStage.put("tokens", assembly.totalTokens());
        long assembleMs = elapsedMs(assembleStart);
        assembleStage.put("durationMs", assembleMs);
        stages.add(assembleStage);
        metrics.recordStage("assemble", Duration.ofMillis(assembleMs));

        SearchOutcome outcome = new SearchOutcome(traceId, requestedKb == null ? "multi" : requestedKb, originalQuery,
                pre.intent().name(), exact, degraded, new ArrayList<>(failedPaths), merged, assembly.items(),
                assembly.dropped(), stages, routing, assembly.totalTokens(), retrievalQuery, new ArrayList<>(modelNames),
                elapsedMs(start), false);
        traceService.saveRetrieval(outcome, actor.userId());
        if (cacheKb != null && cacheKey != null) {
            cache.put(cacheKey, Json.toJson(outcome), props.getCache().getQueryTtl());
        }
        return outcome;
    }

    /** 评测辅助：直接从指定快照检索（绕过发布路由和缓存）。 */
    public SearchOutcome searchOnSnapshot(String kbId, String snapshotId, String query, Integer topK, Actor actor) {
        long start = System.nanoTime();
        String originalQuery = query.trim();
        QueryPreprocessor.PreprocessResult pre = preprocessor.preprocess(originalQuery);
        List<String> principals = AclEvaluator.principalKeys(actor);
        int finalK = topK == null ? props.getRetrieval().getFinalTopK() : Math.max(1, Math.min(50, topK));
        QueryRewriter.RewriteResult rewrite = rewriter.apply(pre.normalizedQuery());
        KbRetrieval r = retrieveSingle(kbId, originalQuery, pre, rewrite, Map.of(), principals, finalK, actor, snapshotId, List.of());
        List<Candidate> merged = new ArrayList<>(r.candidates());
        if (merged.size() > finalK) {
            merged = new ArrayList<>(merged.subList(0, finalK));
        }
        List<Map<String, Object>> stages = new ArrayList<>(r.stages());
        long assembleStart = System.nanoTime();
        int budgetTokens = Math.max(200, props.getSecurity().getPromptMaxChars() / 2);
        ContextAssembler.AssemblyResult assembly = assembler.assemble(kbId, merged, finalK, budgetTokens);
        Map<String, Object> assembleStage = new LinkedHashMap<>();
        assembleStage.put("stage", "assemble");
        assembleStage.put("inputCount", merged.size());
        assembleStage.put("outputCount", assembly.items().size());
        assembleStage.put("dropped", assembly.dropped().size());
        assembleStage.put("tokens", assembly.totalTokens());
        long assembleMs = elapsedMs(assembleStart);
        assembleStage.put("durationMs", assembleMs);
        stages.add(assembleStage);
        metrics.recordStage("assemble", Duration.ofMillis(assembleMs));
        SearchOutcome outcome = new SearchOutcome(TraceContext.traceId(), kbId, originalQuery, pre.intent().name(),
                r.exactMatch(), r.degraded(), r.failedPaths(), merged, assembly.items(), assembly.dropped(), stages,
                r.routing(), assembly.totalTokens(), r.retrievalQuery(), r.modelNames(), elapsedMs(start), false);
        traceService.saveRetrieval(outcome, actor.userId());
        return outcome;
    }

    private KbRetrieval retrieveSingle(String kbId, String originalQuery, QueryPreprocessor.PreprocessResult pre,
                                       QueryRewriter.RewriteResult rewrite, Map<String, Object> filters,
                                       List<String> principals, int finalK, Actor actor, String snapshotOverride,
                                       List<String> anchorChunkIds) {
        long totalStart = System.nanoTime();
        List<Map<String, Object>> stages = new ArrayList<>();
        List<String> failedPaths = new ArrayList<>();
        List<String> modelNames = new ArrayList<>();
        modelNames.add(props.model("embedding").versionTag());
        modelNames.add(props.model("rerank").versionTag());
        DeploymentService.Routing routing = snapshotOverride != null
                ? new DeploymentService.Routing(null, null, snapshotOverride, null, false, false)
                : deploymentService.resolveRouting(kbId, actor);
        Map<String, Object> routingView = new LinkedHashMap<>();
        routingView.put("activeDeploymentId", routing.active() == null ? null : routing.active().id());
        routingView.put("grayDeploymentId", routing.graying() == null ? null : routing.graying().id());
        routingView.put("grayHit", routing.grayHit());
        routingView.put("dualRun", routing.dualRun());
        routingView.put("primarySnapshotId", routing.primarySnapshotId());
        routingView.put("shadowSnapshotId", routing.shadowSnapshotId());
        if (routing.primarySnapshotId() == null) {
            Map<String, Object> st = new LinkedHashMap<>();
            st.put("stage", "routing");
            st.put("degraded", false);
            st.put("detail", "no_active_deployment");
            st.put("durationMs", 0);
            stages.add(st);
            return new KbRetrieval(kbId, List.of(), stages, failedPaths, false, false, routingView,
                    rewrite.retrievalQuery(), modelNames);
        }
        long rewriteStart = System.nanoTime();
        Map<String, Object> rewriteStage = new LinkedHashMap<>();
        rewriteStage.put("stage", "rewrite");
        rewriteStage.put("originalQuery", rewrite.originalQuery() == null ? originalQuery : rewrite.originalQuery());
        rewriteStage.put("rewritten", rewrite.rewritten());
        rewriteStage.put("hyde", rewrite.hyde());
        rewriteStage.put("contextUsed", rewrite.contextUsed());
        rewriteStage.put("rewrittenQuery", rewrite.retrievalQuery());
        rewriteStage.put("retrievalQuery", rewrite.retrievalQuery());
        rewriteStage.put("entities", rewrite.entities() == null ? List.of() : rewrite.entities());
        long rewriteMs = elapsedMs(rewriteStart);
        rewriteStage.put("durationMs", rewriteMs);
        stages.add(rewriteStage);
        metrics.recordStage("rewrite", Duration.ofMillis(rewriteMs));

        String retrievalQuery = rewrite.retrievalQuery();
        String denseQuery = rewrite.hydeText() != null ? rewrite.hydeText() : retrievalQuery;
        String snapshotId = routing.primarySnapshotId();
        int timeoutMs = props.getRetrieval().getPathTimeoutMs();

        List<String> recallQueries = new ArrayList<>();
        if (rewrite.rewritten()) {
            addDistinct(recallQueries, originalQuery);
            addDistinct(recallQueries, retrievalQuery);
        } else {
            addDistinct(recallQueries, retrievalQuery);
        }
        String graphQuery = originalQuery;
        if (rewrite.contextUsed()) {
            String entityTerms = rewrite.entities() == null ? "" : String.join(" ", rewrite.entities());
            String combined = (entityTerms + " " + retrievalQuery).trim();
            if (!combined.isBlank()) {
                graphQuery = combined;
            }
        }
        long recallStart = System.nanoTime();
        List<RecallFuture> recallFutures = new ArrayList<>();
        for (String rq : recallQueries) {
            recallFutures.add(new RecallFuture("bm25", rq, runPath("bm25",
                    () -> bm25Path.recall(kbId, snapshotId, rq, principals, filters, props.getRetrieval().getBm25TopK()),
                    timeoutMs)));
            String denseForQuery = rewrite.hydeText() != null && rq.equals(retrievalQuery) ? denseQuery : rq;
            recallFutures.add(new RecallFuture("dense", rq, runPath("dense",
                    () -> densePath.recall(kbId, snapshotId, denseForQuery, principals, filters,
                            props.getRetrieval().getDenseTopK()), timeoutMs)));
        }
        final String graphRecallQuery = graphQuery;
        recallFutures.add(new RecallFuture("graph", graphRecallQuery, runPath("graph",
                () -> graphPath.recall(kbId, snapshotId, graphRecallQuery, actor, principals, filters,
                        props.getRetrieval().getGraphTopK()),
                timeoutMs)));

        List<PathResult> pathResults = new ArrayList<>();
        boolean degraded = false;
        for (RecallFuture rf : recallFutures) {
            PathResult pr;
            try {
                pr = rf.future().get(timeoutMs + 200L, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                rf.future().cancel(true);
                pr = new PathResult(rf.path(), List.of(), timeoutMs, true, "timeout");
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof KbException ke && ke.code() == ErrorCode.INDEX_MODEL_MISMATCH) {
                    throw ke;
                }
                pr = new PathResult(rf.path(), List.of(), timeoutMs, true, cause == null ? "error" : cause.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                pr = new PathResult(rf.path(), List.of(), timeoutMs, true, "interrupted");
            }
            pathResults.add(pr);
            Map<String, Object> st = new LinkedHashMap<>();
            st.put("stage", pr.path());
            if (recallQueries.size() > 1 && !"graph".equals(rf.path())) {
                st.put("query", rf.query());
            }
            st.put("candidates", pr.candidates().size());
            st.put("shortlisted", pr.candidates().size());
            st.put("durationMs", pr.durationMs());
            st.put("degraded", pr.failed());
            if (pr.failed()) {
                st.put("error", pr.error());
                if (!failedPaths.contains(rf.path())) {
                    failedPaths.add(rf.path());
                }
                degraded = true;
                metrics.increment("retrieval_path_failures", "path", rf.path());
            }
            stages.add(st);
            metrics.recordStage(rf.path(), Duration.ofMillis(pr.durationMs()));
        }
        metrics.recordStage("recall_total", Duration.ofMillis(elapsedMs(recallStart)));

        // R-11 精确匹配：SQL 里带 ACL + 元数据过滤扫库，同时对融合候选做内容检查。
        // 探测词是原查询，加上从里面抽出的编码/数字 token（错误码、ID、型号）。
        long fusionStart = System.nanoTime();
        List<String> probes = exactProbes(originalQuery);
        List<Candidate> exactFromDb = new ArrayList<>();
        if (!probes.isEmpty()) {
            try {
                String rolesArray = PgVectorIndex.arrayLiteral(new ArrayList<>(actor.roles()));
                Set<String> seenExact = new LinkedHashSet<>();
                for (String probe : probes) {
                    if (probe.length() < 3) {
                        continue;
                    }
                    List<Chunk> exactChunks = content.searchExactMatch(kbId, probe, actor.userId(), rolesArray, filters, 10);
                    int rank = 0;
                    for (Chunk c : exactChunks) {
                        rank++;
                        if (!seenExact.add(c.id())) {
                            continue;
                        }
                        exactFromDb.add(new Candidate(c.id(), c.documentId(), c.revisionId(), c.kbId(), c.content(),
                                c.sectionPath(), c.pageNo(), c.parentChunkId(), c.strategyVersion(), c.embeddingVersion(),
                                c.ordinal(), "exact", 1.0, rank, 0.0, null, null, true, null));
                    }
                }
            } catch (Exception e) {
                // 精确扫描失败不能影响检索；词法路径仍能覆盖编码类查询
                metrics.increment("exact_match_scan_failures");
            }
        }
        List<List<Candidate>> lists = new ArrayList<>();
        for (PathResult pr : pathResults) {
            if (!pr.failed()) {
                lists.add(pr.candidates());
            }
        }
        List<Candidate> fused = RrfFusion.fuse(lists, props.getRetrieval().getFusionK());
        Map<String, Candidate> exactMap = new LinkedHashMap<>();
        for (Candidate c : exactFromDb) {
            exactMap.put(c.chunkId(), c);
        }
        for (Candidate c : fused) {
            if (c.content() != null && containsAnyProbe(c.content(), probes)) {
                exactMap.putIfAbsent(c.chunkId(), c.withExact(true));
            }
        }
        List<Candidate> promoted = new ArrayList<>();
        double base = 1000.0;
        int exactIdx = 0;
        Set<String> used = new LinkedHashSet<>();
        for (Candidate c : exactMap.values()) {
            Candidate e = c.withExact(true).withFused(base - exactIdx * 0.001);
            promoted.add(e);
            used.add(c.chunkId());
            exactIdx++;
        }
        List<Candidate> anchorCandidates = loadAnchors(kbId, snapshotId, anchorChunkIds, actor, filters);
        int anchorIdx = 0;
        for (Candidate anchor : anchorCandidates) {
            if (!used.contains(anchor.chunkId())) {
                promoted.add(anchor.withFused(base - 0.5 - anchorIdx * 0.001));
                used.add(anchor.chunkId());
                anchorIdx++;
            }
        }
        for (Candidate c : fused) {
            if (!used.contains(c.chunkId())) {
                promoted.add(c.exactMatch() ? c.withFused(base + 1) : c);
            }
        }
        // H-03 / 上线加固：重排和组装前，对所有存活的候选重新核对当前 PostgreSQL 里的
        // ACL、删除状态、路由快照目标 revision 和元数据过滤。堵住 ACL 异步同步的吊销窗口，
        // 并丢弃存储返回的过期或未审批的快照条目。
        promoted = recheckCandidates(kbId, snapshotId, promoted, actor, filters);
        boolean exactMatch = promoted.stream().anyMatch(Candidate::exactMatch);
        Map<String, Object> fusionStage = new LinkedHashMap<>();
        fusionStage.put("stage", "fusion");
        fusionStage.put("inputCandidates", lists.stream().mapToInt(List::size).sum());
        fusionStage.put("fusedCandidates", fused.size());
        fusionStage.put("exactMatch", exactMatch);
        fusionStage.put("anchorCandidates", anchorCandidates.size());
        fusionStage.put("shortlisted", promoted.size());
        long fusionMs = elapsedMs(fusionStart);
        fusionStage.put("durationMs", fusionMs);
        stages.add(fusionStage);
        metrics.recordStage("fusion", Duration.ofMillis(fusionMs));

        // R-05 重排（重排失败时退回融合顺序）
        long rerankStart = System.nanoTime();
        List<Candidate> finalCandidates;
        Map<String, Object> rerankStage = new LinkedHashMap<>();
        rerankStage.put("stage", "rerank");
        rerankStage.put("model", props.model("rerank").versionTag());
        boolean rerankDegraded = false;
        if (promoted.isEmpty()) {
            finalCandidates = List.of();
            rerankStage.put("inputCount", 0);
            rerankStage.put("outputCount", 0);
            rerankStage.put("rankChanges", List.of());
        } else {
            try {
                RerankerService.RerankOutcome outcome = reranker.rerank(retrievalQuery, promoted,
                        props.getRetrieval().getRerankTopN(), finalK);
                finalCandidates = outcome.candidates();
                rerankStage.put("inputCount", outcome.inputCount());
                rerankStage.put("outputCount", outcome.outputCount());
                rerankStage.put("rankChanges", outcome.rankChanges());
            } catch (Exception e) {
                rerankDegraded = true;
                degraded = true;
                failedPaths.add("rerank");
                metrics.increment("retrieval_path_failures", "path", "rerank");
                List<Candidate> fallback = new ArrayList<>();
                int limit = Math.min(finalK, promoted.size());
                for (int i = 0; i < limit; i++) {
                    Candidate pc = promoted.get(i);
                    double fallbackScore = pc.exactMatch() ? 1.0 : com.example.kb.config.RerankModel.Local.scoreOne(retrievalQuery, pc.content());
                    fallback.add(pc.withRerank(fallbackScore, i + 1));
                }
                finalCandidates = fallback;
                rerankStage.put("inputCount", promoted.size());
                rerankStage.put("outputCount", finalCandidates.size());
                rerankStage.put("rankChanges", List.of());
                rerankStage.put("error", e.getMessage());
            }
        }
        rerankStage.put("degraded", rerankDegraded);
        long rerankMs = elapsedMs(rerankStart);
        rerankStage.put("durationMs", rerankMs);
        stages.add(rerankStage);
        metrics.recordStage("rerank", Duration.ofMillis(rerankMs));

        // B-07 双跑：影子索引检索只记录对比指标，响应仍来自活跃索引
        if (routing.dualRun() && routing.shadowSnapshotId() != null) {
            long dualStart = System.nanoTime();
            Map<String, Object> dualStage = new LinkedHashMap<>();
            dualStage.put("stage", "dual_run");
            dualStage.put("shadowSnapshotId", routing.shadowSnapshotId());
            try {
                String shadow = routing.shadowSnapshotId();
                CompletableFuture<List<Candidate>> s1 = CompletableFuture.supplyAsync(
                        () -> bm25Path.recall(kbId, shadow, retrievalQuery, principals, filters, props.getRetrieval().getBm25TopK()), executor);
                CompletableFuture<List<Candidate>> s2 = CompletableFuture.supplyAsync(
                        () -> densePath.recall(kbId, shadow, denseQuery, principals, filters, props.getRetrieval().getDenseTopK()), executor);
                List<Candidate> shadowCandidates = new ArrayList<>();
                shadowCandidates.addAll(s1.get(timeoutMs, TimeUnit.MILLISECONDS));
                shadowCandidates.addAll(s2.get(timeoutMs, TimeUnit.MILLISECONDS));
                Set<String> primaryIds = new LinkedHashSet<>();
                for (Candidate c : finalCandidates) {
                    primaryIds.add(c.chunkId());
                }
                Set<String> shadowIds = new LinkedHashSet<>();
                for (Candidate c : shadowCandidates) {
                    shadowIds.add(c.chunkId());
                }
                long overlap = shadowIds.stream().filter(primaryIds::contains).count();
                dualStage.put("shadowCandidates", shadowIds.size());
                dualStage.put("primaryCandidates", primaryIds.size());
                dualStage.put("overlap", overlap);
                dualStage.put("sameTopChunk", !finalCandidates.isEmpty() && !shadowCandidates.isEmpty()
                        && finalCandidates.get(0).chunkId().equals(shadowCandidates.get(0).chunkId()));
                dualStage.put("degraded", false);
                metrics.increment("kb_gray_dual_run_queries");
            } catch (Exception e) {
                dualStage.put("degraded", true);
                dualStage.put("error", e.getMessage());
            }
            long dualMs = elapsedMs(dualStart);
            dualStage.put("durationMs", dualMs);
            stages.add(dualStage);
        }

        return new KbRetrieval(kbId, finalCandidates, stages, failedPaths, degraded, exactMatch, routingView,
                retrievalQuery, modelNames);
    }

    /** 结果中的改写阶段用到了历史（即属于后续轮次）时返回 true。 */
    public static boolean contextUsed(SearchOutcome outcome) {
        if (outcome == null || outcome.stages() == null) {
            return false;
        }
        for (Map<String, Object> st : outcome.stages()) {
            if (st != null && "rewrite".equals(st.get("stage")) && Boolean.TRUE.equals(st.get("contextUsed"))) {
                return true;
            }
        }
        return false;
    }

    private static void addDistinct(List<String> queries, String query) {
        if (query == null || query.isBlank()) {
            return;
        }
        String q = query.trim();
        if (!queries.contains(q)) {
            queries.add(q);
        }
    }

    private static List<String> normalizeAnchorIds(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String id : raw) {
            if (id == null || id.isBlank()) {
                continue;
            }
            String trimmed = id.trim();
            if (!out.contains(trimmed)) {
                out.add(trimmed);
            }
            if (out.size() >= 10) {
                break;
            }
        }
        return out;
    }

    /**
     * 召回后的纵深防御：候选必须仍然属于请求的知识库、文档未删除、
     * revision 是路由快照的目标 revision、调用方当前可读该知识库/文档，
     * 且所有元数据过滤仍与当前 PG 状态匹配，才算通过。
     */
    List<Candidate> recheckCandidates(String kbId, String snapshotId, List<Candidate> candidates, Actor actor,
                                              Map<String, Object> filters) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        Kb kb = catalog.findKb(kbId).orElse(null);
        if (kb == null) {
            return List.of();
        }
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElse(null);
        Map<String, String> targetRevisions = snapshot == null ? Map.of() : snapshotIndexer.targetRevisions(snapshot);
        List<Candidate> out = new ArrayList<>();
        for (Candidate c : candidates) {
            Chunk chunk = content.findChunk(c.chunkId()).orElse(null);
            if (chunk == null || !kbId.equals(chunk.kbId())) {
                continue;
            }
            DocumentRecord doc = catalog.findDocument(chunk.documentId(), false).orElse(null);
            if (doc == null || doc.deletedAt() != null || !kbId.equals(doc.kbId())) {
                continue;
            }
            String targetRevision = targetRevisions.get(doc.id());
            if (targetRevision == null || !targetRevision.equals(chunk.revisionId())) {
                continue;
            }
            if (!aclService.canRead(kb, doc, actor)) {
                continue;
            }
            if (!FilterValueCoercer.matches(doc, chunk, filters)) {
                continue;
            }
            out.add(c);
        }
        return out;
    }

    /**
     * 加载上一轮引用的分块作为会话锚点（仅在调用方判定为后续轮次时）。
     * 加入前会按当前文档 revision、ACL 和元数据过滤重新校验锚点。
     */
    private List<Candidate> loadAnchors(String kbId, String snapshotId, List<String> anchorChunkIds, Actor actor,
                                       Map<String, Object> filters) {
        if (anchorChunkIds == null || anchorChunkIds.isEmpty()) {
            return List.of();
        }
        Kb kb = catalog.findKb(kbId).orElse(null);
        if (kb == null) {
            return List.of();
        }
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElse(null);
        Map<String, String> targetRevisions = snapshot == null ? Map.of() : snapshotIndexer.targetRevisions(snapshot);
        List<Candidate> out = new ArrayList<>();
        int rank = 0;
        for (String chunkId : anchorChunkIds) {
            Chunk c = content.findChunk(chunkId).orElse(null);
            if (c == null || !kbId.equals(c.kbId())) {
                continue;
            }
            DocumentRecord doc = catalog.findDocument(c.documentId(), false).orElse(null);
            if (doc == null || doc.deletedAt() != null) {
                continue;
            }
            String targetRevision = targetRevisions.get(doc.id());
            if (targetRevision == null || !targetRevision.equals(c.revisionId())) {
                continue;
            }
            if (!aclService.canRead(kb, doc, actor)) {
                continue;
            }
            if (filters != null) {
                if (filters.get("docId") != null && !String.valueOf(filters.get("docId")).equals(c.documentId())) {
                    continue;
                }
                if (filters.get("version") != null && c.docVersion() != null) {
                    int v;
                    try {
                        v = filters.get("version") instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(filters.get("version")));
                    } catch (NumberFormatException e) {
                        continue;
                    }
                    if (c.docVersion() != v) {
                        continue;
                    }
                }
                if (filters.get("strategyVersion") != null && !String.valueOf(filters.get("strategyVersion")).equals(c.strategyVersion())) {
                    continue;
                }
            }
            rank++;
            out.add(new Candidate(c.id(), c.documentId(), c.revisionId(), c.kbId(), c.content(), c.sectionPath(),
                    c.pageNo(), c.parentChunkId(), c.strategyVersion(), c.embeddingVersion(), c.ordinal(), "anchor",
                    1.0, rank, 0.0, null, null, false, null));
        }
        return out;
    }

    private CompletableFuture<PathResult> runPath(String path, java.util.function.Supplier<List<Candidate>> supplier, int timeoutMs) {
        return CompletableFuture.supplyAsync(() -> {
            long start = System.nanoTime();
            try {
                List<Candidate> candidates = supplier.get();
                return new PathResult(path, candidates, elapsedMs(start), false, null);
            } catch (KbException e) {
                if (e.code() == ErrorCode.INDEX_MODEL_MISMATCH) {
                    throw e;
                }
                return new PathResult(path, List.of(), elapsedMs(start), true, e.getMessage());
            } catch (Throwable e) {
                return new PathResult(path, List.of(), elapsedMs(start), true, e.getMessage() == null ? e.toString() : e.getMessage());
            }
        }, executor);
    }

    /** 从查询中抽出的编码 / ID / 型号探测词，用于 R-11 精确匹配提权。 */
    static List<String> exactProbes(String originalQuery) {
        Set<String> probes = new LinkedHashSet<>();
        if (originalQuery != null) {
            String q = originalQuery.trim();
            // 整句精确提权只用于标识符类查询（错误码、ID、版本号）。
            // 自然语言问题经常正好等于某个章节标题；把该标题下所有分块都提权
            // 会绕过重排，可能把真正的答案分块挤出上下文窗口。
            boolean identifierLike = q.length() >= 3 && q.length() <= 80 && !q.contains(" ")
                    && q.matches("[A-Za-z0-9_.:/#-]+")
                    && (q.matches(".*\\d.*") || q.matches(".*[_:./#-].*"));
            if (identifierLike) {
                probes.add(q);
            }
        }
        if (originalQuery != null) {
            List<java.util.regex.Pattern> patterns = List.of(
                    java.util.regex.Pattern.compile("[A-Za-z][A-Za-z0-9]*(?:[_-][A-Za-z0-9]+)+"),
                    java.util.regex.Pattern.compile("\\d+(?:-\\d+){2,}"),
                    java.util.regex.Pattern.compile("\\d{4}-\\d{2}(?:-\\d{2})?"),
                    java.util.regex.Pattern.compile("\\d+\\.\\d+"),
                    java.util.regex.Pattern.compile("(?<![-\\d])\\d{4,}(?![-\\d])"));
            for (java.util.regex.Pattern p : patterns) {
                java.util.regex.Matcher m = p.matcher(originalQuery);
                while (m.find()) {
                    String token = m.group().trim();
                    if (token.length() < 3) {
                        continue;
                    }
                    // 光秃秃的年份（如 2025）太泛，不能作为精确匹配固定排前
                    if (token.matches("\\d{4}") ) {
                        int year = Integer.parseInt(token);
                        if (year >= 1900 && year <= 2100) {
                            continue;
                        }
                    }
                    probes.add(token);
                }
            }
        }
        List<String> sorted = new ArrayList<>(probes);
        sorted.sort((a, b) -> Integer.compare(b.length(), a.length()));
        return sorted.size() > 6 ? new ArrayList<>(sorted.subList(0, 6)) : sorted;
    }

    static boolean containsAnyProbe(String content, List<String> probes) {
        if (content == null || probes == null) {
            return false;
        }
        String body = content.replaceFirst("^【[^】]*】", "");
        String lower = body.toLowerCase();
        for (String probe : probes) {
            if (probe.length() >= 3 && lower.contains(probe.toLowerCase())) {
                return true;
            }
        }
        return false;
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }
}
