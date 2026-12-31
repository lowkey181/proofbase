package com.example.kb.evaluation;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.Ids;
import com.example.kb.common.Json;
import com.example.kb.common.KbException;
import com.example.kb.common.PageQuery;
import com.example.kb.common.PageResult;
import com.example.kb.common.TextUtil;
import com.example.kb.common.TraceContext;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.BuildTask;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.DocumentRevision;
import com.example.kb.domain.EvalQuestion;
import com.example.kb.domain.Kb;
import com.example.kb.domain.Snapshot;
import com.example.kb.generation.GenerationService;
import com.example.kb.index.IndexEntry;
import com.example.kb.index.SearchHit;
import com.example.kb.index.SnapshotIndexer;
import com.example.kb.index.vector.VectorIndex;
import com.example.kb.observability.MetricsService;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.EvalRepository;
import com.example.kb.retrieval.Candidate;
import com.example.kb.retrieval.RetrievalService;
import com.example.kb.retrieval.SearchOutcome;
import com.example.kb.security.AclService;
import com.example.kb.security.Authz;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V-01..V-10 评测服务：对某个快照跑固定评测集，计算检索 / 索引 / 生成 / 端到端指标
 * （都带明确的分子和分母），抽样人工审核，生成带误报统计的回归对比矩阵，
 * 同时充当 B-05 构建评测门禁。
 */
@Service
public class EvalService implements BuildEvalGate {

    private static final Logger log = LoggerFactory.getLogger(EvalService.class);

    private final KbProperties props;
    private final EvalRepository evalRepo;
    private final BuildRepository builds;
    private final CatalogRepository catalog;
    private final ContentRepository content;
    private final SnapshotIndexer snapshotIndexer;
    private final RetrievalService retrievalService;
    private final GenerationService generationService;
    private final VectorIndex vectorIndex;
    private final EmbeddingModel embeddingModel;
    private final MetricsService metrics;
    private final EvalQuestionSeeder seeder;
    private final AclService aclService;
    private final ExecutorService executor;

    public EvalService(KbProperties props, EvalRepository evalRepo, BuildRepository builds, CatalogRepository catalog,
                       ContentRepository content, SnapshotIndexer snapshotIndexer, RetrievalService retrievalService,
                       GenerationService generationService, VectorIndex vectorIndex, EmbeddingModel embeddingModel,
                       MetricsService metrics, EvalQuestionSeeder seeder, AclService aclService, ExecutorService executor) {
        this.props = props;
        this.evalRepo = evalRepo;
        this.builds = builds;
        this.catalog = catalog;
        this.content = content;
        this.snapshotIndexer = snapshotIndexer;
        this.retrievalService = retrievalService;
        this.generationService = generationService;
        this.vectorIndex = vectorIndex;
        this.embeddingModel = embeddingModel;
        this.metrics = metrics;
        this.seeder = seeder;
        this.aclService = aclService;
        this.executor = executor;
    }

    // ---------- 运行管理 ----------

    public String startRun(String kbId, String snapshotId, String evalSetVersion, String baselineRunId, Actor actor) {
        if (kbId == null || kbId.isBlank()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "kbId 不能为空");
        }
        aclService.requireWriteKb(kbId, actor);
        String snapshot = snapshotId;
        if (snapshot == null || snapshot.isBlank()) {
            Snapshot latest = builds.latestValidSnapshot(kbId).orElseThrow(() ->
                    new KbException(ErrorCode.BUILD_STATE_INVALID, "没有可评测的快照"));
            snapshot = latest.id();
        }
        Snapshot snap = builds.findSnapshot(snapshot).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "快照不存在"));
        if (!snap.kbId().equals(kbId)) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "快照不属于该知识空间");
        }
        if ("PURGED".equals(snap.status()) || "BUILDING".equals(snap.status())) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "快照状态不可评测: " + snap.status());
        }
        String version = evalSetVersion == null || evalSetVersion.isBlank() ? props.getEval().getDefaultSetVersion() : evalSetVersion;
        String baseline = baselineRunId;
        if (baseline == null || baseline.isBlank()) {
            baseline = findLatestBaseline(kbId, null);
        } else {
            Map<String, Object> baselineRun = evalRepo.findRun(baseline)
                    .orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "基线评测运行不存在"));
            if (!kbId.equals(str(baselineRun.get("kb_id")))) {
                throw new KbException(ErrorCode.VALIDATION_FAILED, "基线评测运行不属于当前知识空间");
            }
            if (!"SUCCEEDED".equals(str(baselineRun.get("status"))) || baselineRun.get("metrics_json") == null) {
                throw new KbException(ErrorCode.VALIDATION_FAILED, "基线评测运行未成功完成，不能作为基线");
            }
            String baselineSnapshot = str(baselineRun.get("snapshot_id"));
            if (baselineSnapshot == null || builds.findSnapshot(baselineSnapshot)
                    .map(s -> "PURGED".equals(s.status())).orElse(true)) {
                throw new KbException(ErrorCode.VALIDATION_FAILED, "基线评测对应的快照已清理，不能作为基线");
            }
        }
        String runId = Ids.newId();
        evalRepo.insertRun(runId, kbId, snapshot, "1", version, gitCommit(), baseline);
        if (props.getBuild().isAsync()) {
            final String id = runId;
            executor.submit(() -> {
                try {
                    executeRun(id);
                } catch (Exception e) {
                    log.warn("eval run failed runId={} error={}", id, e.getMessage());
                    markRunFailed(id, e);
                }
            });
        } else {
            try {
                executeRun(runId);
            } catch (RuntimeException e) {
                markRunFailed(runId, e);
                throw e;
            }
        }
        return runId;
    }

    private void markRunFailed(String runId, Exception e) {
        try {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("error", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            error.put("failedAt", java.time.Instant.now().toString());
            evalRepo.finishRun(runId, "FAILED", error);
        } catch (Exception ex) {
            log.warn("failed to mark eval run FAILED runId={} error={}", runId, ex.getMessage());
        }
    }

    public void executeRun(String runId) {
        executeRunInternal(runId);
    }

    private Map<String, Object> executeRunInternal(String runId) {
        Map<String, Object> run = evalRepo.findRun(runId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "评测运行不存在"));
        String kbId = str(run.get("kb_id"));
        String snapshotId = str(run.get("snapshot_id"));
        String evalVersion = run.get("eval_set_version") == null ? props.getEval().getDefaultSetVersion() : str(run.get("eval_set_version"));
        // 优先使用知识库自己的问题；只有知识库一个问题都没有时才退回全局语料库，
        // 这样示例语料仍然可用，用户的知识库也不会被它污染。
        List<EvalQuestion> questionSet = evalRepo.listQuestionsByKb(kbId, evalVersion, 2000, 0);
        if (questionSet.isEmpty()) {
            seeder.seedIfEmpty(evalVersion);
            questionSet = evalRepo.listGlobalQuestions(evalVersion, 2000, 0);
        }
        Kb kb = catalog.findKb(kbId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "知识空间不存在"));
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "快照不存在"));
        Actor owner = new Actor(kb.ownerId(), Set.of());
        int k = props.getEval().getK();

        // B-05/V-01：只对预期分块能在当前快照里解析到的问题打分；
        // 否则不相关的知识库（或只包含部分语料的知识库）会被那些指向它没有的文档的问题误杀。
        List<EvalQuestion> questions = new ArrayList<>();
        Map<String, Set<String>> expectedByQuestion = new LinkedHashMap<>();
        for (EvalQuestion q : questionSet) {
            Set<String> resolved = resolveExpected(snapshot, q);
            if (!resolved.isEmpty()) {
                questions.add(q);
                expectedByQuestion.put(q.id(), resolved);
            }
        }
        int notApplicable = questionSet.size() - questions.size();

        int hits = 0;
        int correctAnswers = 0;
        double sumRecall = 0;
        double sumMrr = 0;
        double sumNdcg = 0;
        double sumFaithfulness = 0;
        int recallDeficient = 0;
        int rankingPoor = 0;
        int correctCitations = 0;
        int totalCitations = 0;
        long promptTokens = 0;
        long completionTokens = 0;
        double generationCost = 0;
        List<Double> latencies = new ArrayList<>();
        List<Double> retrievalLatencies = new ArrayList<>();
        List<Double> firstTokenLatencies = new ArrayList<>();
        List<String> sampledIds = new ArrayList<>();
        List<Map<String, Object>> caseViews = new ArrayList<>();

        for (EvalQuestion q : questions) {
            String traceId = TraceContext.newTraceId();
            TraceContext.setTraceId(traceId);
            try {
                Set<String> expected = expectedByQuestion.getOrDefault(q.id(), Set.of());
                SearchOutcome retrieval = retrievalService.searchOnSnapshot(kbId, snapshotId, q.query(), k, owner);
                retrievalLatencies.add(retrieval.retrievalLatencyMs());
                List<String> retrievedIds = new ArrayList<>();
                for (Candidate c : retrieval.candidates()) {
                    retrievedIds.add(c.chunkId());
                }
                double recall = MetricsCalculator.recallAtK(retrievedIds, expected, k);
                boolean hit = MetricsCalculator.hitAtK(retrievedIds, expected, k);
                Integer rank = MetricsCalculator.firstHitRank(retrievedIds, expected, k);
                double mrr = MetricsCalculator.mrr(rank);
                double ndcg = MetricsCalculator.ndcgAtK(retrievedIds, expected, k);
                if (hit) {
                    hits++;
                }
                if (!expected.isEmpty() && recall < 1.0) {
                    if (hit) {
                        rankingPoor++;
                    } else {
                        recallDeficient++;
                    }
                }
                sumRecall += recall;
                sumMrr += mrr;
                sumNdcg += ndcg;
                GenerationService.QueryResponse resp = generationService.answerForOutcome(retrieval, q.query(), owner);
                double faith = computeFaithfulness(resp);
                sumFaithfulness += faith;
                int[] cit = citationStats(resp, expected, q);
                correctCitations += cit[0];
                totalCitations += cit[1];
                boolean autoCorrect = hit && !resp.insufficientEvidence() && cit[1] > 0 && cit[0] == cit[1] && faith >= 0.5;
                if (autoCorrect) {
                    correctAnswers++;
                }
                int tokens = resp.promptTokens() + resp.completionTokens();
                promptTokens += resp.promptTokens();
                completionTokens += resp.completionTokens();
                generationCost += resp.cost();
                latencies.add(resp.latencyMs());
                double firstToken = resp.firstTokenMs() != null ? resp.firstTokenMs() : resp.latencyMs();
                firstTokenLatencies.add(firstToken);
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("query", q.query());
                detail.put("category", q.category());
                detail.put("expectedChunkIds", new ArrayList<>(expected));
                detail.put("retrievedChunkIds", retrievedIds);
                detail.put("rank", rank);
                detail.put("mrr", mrr);
                detail.put("ndcgAtK", ndcg);
                detail.put("answer", resp.answer());
                detail.put("citations", resp.citations());
                detail.put("insufficientEvidence", resp.insufficientEvidence());
                detail.put("traceId", resp.traceId());
                detail.put("hit", hit);
                detail.put("autoCorrect", autoCorrect);
                detail.put("firstTokenMs", firstToken);
                evalRepo.insertCaseResult(Ids.newId(), runId, q.id(), resp.traceId(), hit, rank, recall, autoCorrect,
                        faith, cit[1] == 0 ? 0.0 : (double) cit[0] / cit[1], resp.latencyMs(), tokens, resp.cost(),
                        autoCorrect, Json.toJson(detail));
                Map<String, Object> cv = new LinkedHashMap<>();
                cv.put("questionId", q.id());
                cv.put("hit", hit);
                cv.put("autoCorrect", autoCorrect);
                cv.put("faithfulness", faith);
                cv.put("citationAccuracy", cit[1] == 0 ? 0.0 : (double) cit[0] / cit[1]);
                cv.put("latencyMs", resp.latencyMs());
                cv.put("firstTokenMs", firstToken);
                cv.put("tokens", tokens);
                caseViews.add(cv);
            } finally {
                TraceContext.clear();
            }
        }
        int total = questions.size();
        Map<String, Object> retrievalMetrics = new LinkedHashMap<>();
        retrievalMetrics.put("k", k);
        retrievalMetrics.put("recallAtK", MetricsCalculator.rate(sumRecall, total));
        retrievalMetrics.put("hitRateAtK", MetricsCalculator.rate(hits, total));
        retrievalMetrics.put("mrr", MetricsCalculator.rate(sumMrr, total));
        retrievalMetrics.put("ndcgAtK", MetricsCalculator.rate(sumNdcg, total));
        retrievalMetrics.put("recallDeficientCases", recallDeficient);
        retrievalMetrics.put("rankingPoorCases", rankingPoor);
        retrievalMetrics.put("totalQuestions", total);

        int sampleSize = Math.min(total, Math.max(props.getEval().getHumanSampleMin(),
                (int) Math.ceil(total * props.getEval().getHumanSampleRatio())));
        List<Map<String, Object>> shuffledCases = new ArrayList<>(caseViews);
        Collections.shuffle(shuffledCases, new Random(runId.hashCode()));
        for (int i = 0; i < sampleSize && i < shuffledCases.size(); i++) {
            sampledIds.add(String.valueOf(shuffledCases.get(i).get("questionId")));
        }
        Map<String, Object> generationMetrics = new LinkedHashMap<>();
        generationMetrics.put("faithfulness", MetricsCalculator.rate(sumFaithfulness, total));
        generationMetrics.put("answerAccuracy", MetricsCalculator.rate(correctAnswers, total));
        generationMetrics.put("citationAccuracy", MetricsCalculator.rate(correctCitations, totalCitations));
        generationMetrics.put("humanReviewSample", sampledIds);
        generationMetrics.put("humanReviewSampleSize", sampledIds.size());
        generationMetrics.put("humanReviewSampleRatio", total == 0 ? 0 : (double) sampledIds.size() / total);

        Map<String, Object> indexMetrics = new LinkedHashMap<>();
        Map<String, Object> ann = annRecall(kbId, snapshot, questions, owner, k);
        indexMetrics.put("annRecall", ann);

        Map<String, Object> latency = new LinkedHashMap<>();
        latency.put("p50", MetricsCalculator.percentile(latencies, 50));
        latency.put("p95", MetricsCalculator.percentile(latencies, 95));
        latency.put("p99", MetricsCalculator.percentile(latencies, 99));
        latency.put("avg", MetricsCalculator.mean(latencies));
        latency.put("count", latencies.size());
        Map<String, Object> tokenMetrics = new LinkedHashMap<>();
        tokenMetrics.put("promptTokens", promptTokens);
        tokenMetrics.put("completionTokens", completionTokens);
        tokenMetrics.put("totalTokens", promptTokens + completionTokens);
        tokenMetrics.put("count", total);

        KbProperties.ModelProps genModel = props.model("generation");
        KbProperties.ModelProps embModel = props.model("embedding");
        KbProperties.ModelProps rerankModel = props.model("rerank");
        long embTokens = questions.stream().mapToLong(q -> TextUtil.estimateTokens(q.query())).sum();
        double embCost = embTokens / 1000.0 * embModel.getPriceInputPer1k();
        double rerankCost = 0.0;
        double totalCost = generationCost + embCost + rerankCost;
        Map<String, Object> byModel = new LinkedHashMap<>();
        Map<String, Object> genEntry = new LinkedHashMap<>();
        genEntry.put("kind", "generation");
        genEntry.put("model", genModel.versionTag());
        genEntry.put("calls", total);
        genEntry.put("promptTokens", promptTokens);
        genEntry.put("completionTokens", completionTokens);
        genEntry.put("cost", generationCost);
        genEntry.put("priceInputPer1k", genModel.getPriceInputPer1k());
        genEntry.put("priceOutputPer1k", genModel.getPriceOutputPer1k());
        byModel.put("generation:" + genModel.versionTag(), genEntry);
        Map<String, Object> embEntry = new LinkedHashMap<>();
        embEntry.put("kind", "embedding");
        embEntry.put("model", embModel.versionTag());
        embEntry.put("calls", total);
        embEntry.put("tokens", embTokens);
        embEntry.put("cost", embCost);
        embEntry.put("estimated", true);
        byModel.put("embedding:" + embModel.versionTag(), embEntry);
        Map<String, Object> rerankEntry = new LinkedHashMap<>();
        rerankEntry.put("kind", "rerank");
        rerankEntry.put("model", rerankModel.versionTag());
        rerankEntry.put("calls", total);
        rerankEntry.put("tokens", 0);
        rerankEntry.put("cost", rerankCost);
        rerankEntry.put("estimated", true);
        byModel.put("rerank:" + rerankModel.versionTag(), rerankEntry);
        Map<String, Object> cost = new LinkedHashMap<>();
        cost.put("total", totalCost);
        cost.put("currency", "CNY");
        cost.put("calls", total);
        cost.put("byModel", byModel);

        Map<String, Object> endToEnd = new LinkedHashMap<>();
        endToEnd.put("latencyMs", latency);
        endToEnd.put("tokens", tokenMetrics);
        endToEnd.put("cost", cost);

        // 第 8 节性能证据：相对基线目标的实测延迟以及测试条件。
        Map<String, Object> performance = new LinkedHashMap<>();
        Map<String, Object> searchPerf = latencyStats(retrievalLatencies);
        searchPerf.put("targetP99Ms", 1500);
        searchPerf.put("passed", asDouble(searchPerf.get("p99")) <= 1500.0);
        performance.put("searchLatencyMs", searchPerf);
        Map<String, Object> firstTokenPerf = latencyStats(firstTokenLatencies);
        firstTokenPerf.put("targetP95Ms", 2000);
        firstTokenPerf.put("passed", asDouble(firstTokenPerf.get("p95")) <= 2000.0);
        performance.put("streamFirstTokenMs", firstTokenPerf);
        Map<String, Object> answerPerf = latencyStats(latencies);
        answerPerf.put("targetP99Ms", 8000);
        answerPerf.put("passed", asDouble(answerPerf.get("p99")) <= 8000.0);
        performance.put("answerLatencyMs", answerPerf);
        performance.put("importThroughput", importThroughput(snapshot));
        performance.put("conditions", testConditions(snapshot));

        Map<String, Object> gate = new LinkedHashMap<>();
        KbProperties.Eval.Gate thresholds = props.getEval().getGate();
        List<String> reasons = new ArrayList<>();
        boolean skipped = false;
        String skipReason = null;
        int minApplicable = Math.max(1, thresholds.getMinApplicableQuestions());
        if (total == 0) {
            skipped = true;
            skipReason = "no_applicable_questions";
            reasons.add("gate_skipped: " + skipReason);
        } else if (total < minApplicable) {
            skipped = true;
            skipReason = "insufficient_applicable_questions";
            reasons.add("gate_skipped: " + skipReason + " (applicable=" + total + " < " + minApplicable + ")");
        } else {
            Double recallVal = rateValue(retrievalMetrics.get("recallAtK"));
            Double faithVal = rateValue(generationMetrics.get("faithfulness"));
            Double citationVal = rateValue(generationMetrics.get("citationAccuracy"));
            if (recallVal == null || recallVal < thresholds.getMinRecallAtK()) {
                reasons.add("recallAtK=" + recallVal + " < " + thresholds.getMinRecallAtK());
            }
            if (faithVal == null || faithVal < thresholds.getMinFaithfulness()) {
                reasons.add("faithfulness=" + faithVal + " < " + thresholds.getMinFaithfulness());
            }
            if (citationVal == null || citationVal < thresholds.getMinCitationAccuracy()) {
                reasons.add("citationAccuracy=" + citationVal + " < " + thresholds.getMinCitationAccuracy());
            }
        }
        gate.put("passed", !skipped && reasons.isEmpty());
        gate.put("verified", !skipped);
        gate.put("skipped", skipped);
        if (skipped) {
            gate.put("skipReason", skipReason);
        }
        gate.put("applicableQuestions", total);
        gate.put("questionSetSize", questionSet.size());
        gate.put("minApplicableQuestions", minApplicable);
        gate.put("thresholds", Map.of("minRecallAtK", thresholds.getMinRecallAtK(),
                "minFaithfulness", thresholds.getMinFaithfulness(),
                "minCitationAccuracy", thresholds.getMinCitationAccuracy()));
        gate.put("reasons", reasons);

        Map<String, Object> metricsMap = new LinkedHashMap<>();
        metricsMap.put("questionCount", total);
        metricsMap.put("questionSetSize", questionSet.size());
        metricsMap.put("notApplicableQuestions", notApplicable);
        metricsMap.put("evalSetVersion", evalVersion);
        metricsMap.put("retrieval", retrievalMetrics);
        metricsMap.put("generation", generationMetrics);
        metricsMap.put("index", indexMetrics);
        metricsMap.put("endToEnd", endToEnd);
        metricsMap.put("performance", performance);
        metricsMap.put("gate", gate);
        evalRepo.finishRun(runId, "SUCCEEDED", metricsMap);
        return metricsMap;
    }

    @Override
    public BuildEvalGate.Result evaluateForGate(String kbId, String snapshotId, String evalSetVersion, String gitCommit) {
        String runId = Ids.newId();
        String baseline = findLatestBaseline(kbId, null);
        evalRepo.insertRun(runId, kbId, snapshotId, "1",
                evalSetVersion == null ? props.getEval().getDefaultSetVersion() : evalSetVersion, gitCommit, baseline);
        Map<String, Object> metricsMap;
        try {
            metricsMap = executeRunInternal(runId);
        } catch (RuntimeException e) {
            markRunFailed(runId, e);
            throw e;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> gate = (Map<String, Object>) metricsMap.get("gate");
        boolean passed = Boolean.TRUE.equals(gate.get("passed"));
        @SuppressWarnings("unchecked")
        List<String> reasons = new ArrayList<>((List<String>) gate.get("reasons"));
        if (baseline != null) {
            try {
                Map<String, Object> report = buildReportInternal(runId, evalRepo.findRun(runId).orElseThrow());
                Object regObj = report.get("regressionGate");
                metricsMap.put("regressionGate", regObj);
                if (regObj instanceof Map<?, ?> reg && Boolean.FALSE.equals(reg.get("passed"))) {
                    passed = false;
                    Object regReasons = reg.get("reasons");
                    if (regReasons instanceof List<?> list) {
                        for (Object o : list) {
                            reasons.add("regression: " + o);
                        }
                    } else {
                        reasons.add("regression gate failed");
                    }
                }
            } catch (RuntimeException e) {
                markRunFailed(runId, e);
                throw e;
            }
        }
        gate.put("passed", passed);
        gate.put("reasons", reasons);
        metricsMap.put("evalRunId", runId);
        evalRepo.finishRun(runId, "SUCCEEDED", metricsMap);
        return new BuildEvalGate.Result(passed, passed ? null : String.join("; ", reasons), metricsMap);
    }

    // ---------- 报告 ----------

    public Map<String, Object> buildReport(String runId, Actor actor) {
        Map<String, Object> run = evalRepo.findRun(runId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "评测运行不存在"));
        aclService.requireReadKb(str(run.get("kb_id")), actor);
        return buildReportInternal(runId, run);
    }

    private Map<String, Object> buildReportInternal(String runId, Map<String, Object> run) {
        Map<String, Object> metrics = run.get("metrics_json") == null ? Map.of() : Json.toMap(str(run.get("metrics_json")));
        List<Map<String, Object>> cases = evalRepo.listCaseResults(runId);
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("runId", runId);
        report.put("kbId", run.get("kb_id"));
        report.put("snapshotId", run.get("snapshot_id"));
        report.put("evalSetVersion", run.get("eval_set_version"));
        report.put("gitCommit", run.get("git_commit"));
        report.put("status", run.get("status"));
        report.put("createdAt", run.get("created_at"));
        report.put("finishedAt", run.get("finished_at"));
        report.put("parameters", parameterTable());
        report.put("current", metrics);
        report.put("validation", Map.of("valid", false, "errors", List.of()));

        String baselineRunId = run.get("baseline_run_id") == null ? null : str(run.get("baseline_run_id"));
        Map<String, Object> baselineRun = null;
        if (baselineRunId != null && !baselineRunId.isBlank()) {
            baselineRun = evalRepo.findRun(baselineRunId).orElse(null);
            if (baselineRun != null && !str(run.get("kb_id")).equals(str(baselineRun.get("kb_id")))) {
                throw new KbException(ErrorCode.VALIDATION_FAILED, "基线评测运行不属于当前知识空间");
            }
            if (baselineRun != null && baselineRun.get("metrics_json") == null) {
                baselineRun = null;
            }
        }
        if (baselineRun == null) {
            report.put("hasBaseline", false);
            report.put("baselineRunId", null);
            report.put("baseline", null);
            report.put("baselineNote", "无基线");
            report.put("comparison", null);
            report.put("regressionGate", null);
        } else {
            report.put("hasBaseline", true);
            report.put("baselineRunId", baselineRunId);
            Map<String, Object> baselineMetrics = Json.toMap(str(baselineRun.get("metrics_json")));
            report.put("baseline", baselineMetrics);
            Map<String, Object> comparison = buildComparison(runId, baselineRunId, cases);
            report.put("comparison", comparison);
            // V-06：相对基线运行的回归阈值门禁（回归超过限制时让 CI 失败）。
            double maxRegression = props.getEval().getGate().getMaxRegressionRate();
            Object rateObj = comparison.get("percentages") instanceof Map<?, ?> pm ? pm.get("regressionRate") : null;
            Double regressionValue = rateObj instanceof Map<?, ?> rm && rm.get("value") instanceof Number n ? n.doubleValue() : null;
            boolean regressionPassed = regressionValue == null || regressionValue <= maxRegression;
            Map<String, Object> regressionGate = new LinkedHashMap<>();
            regressionGate.put("baselineRunId", baselineRunId);
            regressionGate.put("comparableQuestions", comparison.get("comparableQuestions"));
            regressionGate.put("regressions", comparison.get("regressions"));
            regressionGate.put("regressionRate", rateObj);
            regressionGate.put("threshold", maxRegression);
            regressionGate.put("passed", regressionPassed);
            regressionGate.put("reasons", regressionPassed ? List.of()
                    : List.of("regressionRate=" + regressionValue + " > " + maxRegression));
            report.put("regressionGate", regressionGate);
        }
        List<String> errors = EvalReportValidator.validate(report);
        report.put("validation", Map.of("valid", errors.isEmpty(), "errors", errors));
        if (!errors.isEmpty()) {
            throw new KbException(ErrorCode.EVAL_REPORT_INVALID, "评测报告校验失败: " + String.join("; ", errors));
        }
        return report;
    }

    private static boolean effectiveCorrect(Map<String, Object> c) {
        Object humanAnswer = c.get("human_answer_correct");
        if (humanAnswer != null) {
            return Boolean.TRUE.equals(humanAnswer);
        }
        String verdict = c.get("human_verdict") == null ? null : str(c.get("human_verdict")).toUpperCase();
        if ("CORRECT".equals(verdict)) {
            return true;
        }
        if ("WRONG".equals(verdict) || "INCORRECT".equals(verdict)) {
            return false;
        }
        return Boolean.TRUE.equals(c.get("answer_correct")) || Boolean.TRUE.equals(c.get("auto_correct"));
    }

    private Map<String, Object> buildComparison(String runId, String baselineRunId, List<Map<String, Object>> cases) {
        List<Map<String, Object>> baselineCases = evalRepo.listCaseResults(baselineRunId);
        Map<String, Boolean> before = new LinkedHashMap<>();
        for (Map<String, Object> c : baselineCases) {
            before.put(str(c.get("question_id")), effectiveCorrect(c));
        }
        Map<String, Boolean> after = new LinkedHashMap<>();
        for (Map<String, Object> c : cases) {
            after.put(str(c.get("question_id")), effectiveCorrect(c));
        }
        int brAr = 0;
        int brAw = 0;
        int bwAr = 0;
        int bwAw = 0;
        int comparable = 0;
        List<String> regressions = new ArrayList<>();
        List<String> fixes = new ArrayList<>();
        for (String qid : before.keySet()) {
            if (!after.containsKey(qid)) {
                continue;
            }
            comparable++;
            boolean b = before.get(qid);
            boolean a = after.get(qid);
            if (b && a) {
                brAr++;
            } else if (b) {
                brAw++;
                regressions.add(qid);
            } else if (a) {
                bwAr++;
                fixes.add(qid);
            } else {
                bwAw++;
            }
        }
        int autoCorrect = 0;
        int falsePositive = 0;
        int humanReviewed = 0;
        int humanAnswerReviewed = 0;
        int humanAnswerCorrect = 0;
        int humanCitationReviewed = 0;
        int humanCitationCorrect = 0;
        for (Map<String, Object> c : cases) {
            boolean auto = Boolean.TRUE.equals(c.get("auto_correct")) || Boolean.TRUE.equals(c.get("answer_correct"));
            Object humanAnswer = c.get("human_answer_correct");
            String verdict = c.get("human_verdict") == null ? null : str(c.get("human_verdict")).toUpperCase();
            if (humanAnswer != null || verdict != null || c.get("human_citation_correct") != null) {
                humanReviewed++;
            }
            if (humanAnswer != null) {
                humanAnswerReviewed++;
                if (Boolean.TRUE.equals(humanAnswer)) {
                    humanAnswerCorrect++;
                }
            } else if ("CORRECT".equals(verdict) || "WRONG".equals(verdict) || "INCORRECT".equals(verdict)) {
                humanAnswerReviewed++;
                if ("CORRECT".equals(verdict)) {
                    humanAnswerCorrect++;
                }
            }
            Object humanCitation = c.get("human_citation_correct");
            if (humanCitation != null) {
                humanCitationReviewed++;
                if (Boolean.TRUE.equals(humanCitation)) {
                    humanCitationCorrect++;
                }
            }
            if (auto) {
                autoCorrect++;
                boolean humanSaysWrong = Boolean.FALSE.equals(humanAnswer)
                        || "WRONG".equals(verdict) || "INCORRECT".equals(verdict);
                if (humanSaysWrong) {
                    falsePositive++;
                }
            }
        }
        Map<String, Object> humanReview = new LinkedHashMap<>();
        humanReview.put("reviewedCases", humanReviewed);
        humanReview.put("answerReviewedCases", humanAnswerReviewed);
        humanReview.put("citationReviewedCases", humanCitationReviewed);
        humanReview.put("answerAccuracy", MetricsCalculator.rate(humanAnswerCorrect, humanAnswerReviewed));
        humanReview.put("citationAccuracy", MetricsCalculator.rate(humanCitationCorrect, humanCitationReviewed));
        Map<String, Object> matrix = new LinkedHashMap<>();
        matrix.put("beforeRightAfterRight", brAr);
        matrix.put("beforeRightAfterWrong", brAw);
        matrix.put("beforeWrongAfterRight", bwAr);
        matrix.put("beforeWrongAfterWrong", bwAw);
        Map<String, Object> percentages = new LinkedHashMap<>();
        percentages.put("regressionRate", MetricsCalculator.rate(brAw, comparable));
        percentages.put("fixRate", MetricsCalculator.rate(bwAr, comparable));
        percentages.put("passRateBefore", MetricsCalculator.rate(brAr + brAw, comparable));
        percentages.put("passRateAfter", MetricsCalculator.rate(brAr + bwAr, comparable));
        Map<String, Object> falsePositiveMap = MetricsCalculator.rate(falsePositive, autoCorrect);
        Map<String, Object> comparison = new LinkedHashMap<>();
        comparison.put("baselineRunId", baselineRunId);
        comparison.put("totalQuestions", after.size());
        comparison.put("comparableQuestions", comparable);
        comparison.put("matrix", matrix);
        comparison.put("regressions", regressions);
        comparison.put("fixes", fixes);
        comparison.put("falsePositive", falsePositiveMap);
        comparison.put("humanReview", humanReview);
        comparison.put("percentages", percentages);
        return comparison;
    }

    public Map<String, Object> reportWithMarkdown(String runId, Actor actor) {
        Map<String, Object> run = evalRepo.findRun(runId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "评测运行不存在"));
        aclService.requireReadKb(str(run.get("kb_id")), actor);
        Map<String, Object> report = buildReportInternal(runId, run);
        Map<String, Object> out = new LinkedHashMap<>(report);
        out.put("markdown", EvalReportRenderer.markdown(report));
        return out;
    }

    public int review(String runId, String questionId, String verdict, Actor actor) {
        return review(runId, questionId, verdict, null, null, null, actor);
    }

    /** 人工审核：答案正确性、引用正确性、审核人和备注都会落库，供矩阵使用。 */
    public int review(String runId, String questionId, String verdict, Boolean answerCorrect, Boolean citationCorrect,
                      String comment, Actor actor) {
        Map<String, Object> run = evalRepo.findRun(runId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "评测运行不存在"));
        aclService.requireWriteKb(str(run.get("kb_id")), actor);
        String v = verdict == null || verdict.isBlank() ? null : verdict.trim().toUpperCase();
        if (v != null && !v.equals("CORRECT") && !v.equals("WRONG")) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "verdict 只能为 CORRECT 或 WRONG");
        }
        if (answerCorrect == null && citationCorrect == null && v == null) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "至少需要提供 answerCorrect、citationCorrect 或 verdict 之一");
        }
        String storedVerdict;
        Boolean storedAnswer;
        if (answerCorrect != null) {
            storedAnswer = answerCorrect;
            storedVerdict = answerCorrect ? "CORRECT" : "WRONG";
        } else if (v != null) {
            storedAnswer = "CORRECT".equals(v);
            storedVerdict = v;
        } else {
            storedAnswer = null;
            storedVerdict = null;
        }
        String trimmedComment = comment == null ? null : (comment.length() > 1000 ? comment.substring(0, 1000) : comment);
        int updated = evalRepo.updateHumanReview(runId, questionId, storedVerdict, storedAnswer, citationCorrect,
                actor.userId(), trimmedComment);
        if (updated == 0) {
            throw new KbException(ErrorCode.RESOURCE_NOT_FOUND, "评测用例不存在");
        }
        return updated;
    }

    // ---------- 问题与失败样本 ----------

    public PageResult<EvalQuestion> listQuestions(String version, PageQuery page) {
        List<EvalQuestion> items = evalRepo.listQuestions(version, page.size(), page.offset());
        return PageResult.of(items, page, evalRepo.countQuestions(version));
    }

    /** 列出某个知识库的问题（kbId == null 时保持旧的全量问题列表行为）。 */
    public PageResult<EvalQuestion> listQuestions(String kbId, String version, PageQuery page, Actor actor) {
        if (kbId == null || kbId.isBlank()) {
            Authz.requireAdmin(actor);
            return listQuestions(version, page);
        }
        aclService.requireReadKb(kbId, actor);
        List<EvalQuestion> items = evalRepo.listQuestionsByKb(kbId, version, page.size(), page.offset());
        return PageResult.of(items, page, evalRepo.countQuestionsByKb(kbId, version));
    }

    /** 单次评测运行详情，带知识库读权限校验。 */
    public Map<String, Object> getRun(String runId, Actor actor) {
        Map<String, Object> run = evalRepo.findRun(runId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "评测运行不存在"));
        aclService.requireReadKb(str(run.get("kb_id")), actor);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", run.get("id"));
        out.put("kbId", run.get("kb_id"));
        out.put("snapshotId", run.get("snapshot_id"));
        out.put("version", run.get("version"));
        out.put("evalSetVersion", run.get("eval_set_version"));
        out.put("gitCommit", run.get("git_commit"));
        out.put("baselineRunId", run.get("baseline_run_id"));
        out.put("status", run.get("status"));
        Object metrics = run.get("metrics_json");
        out.put("metrics", metrics == null ? null : Json.toMap(String.valueOf(metrics)));
        out.put("createdAt", run.get("created_at"));
        out.put("finishedAt", run.get("finished_at"));
        return out;
    }

    /** 失败样本列表，带知识库读权限校验（只有管理员能看全部知识库）。 */
    public PageResult<Map<String, Object>> listFailedSamples(String kbId, PageQuery page, Actor actor) {
        if (kbId == null || kbId.isBlank()) {
            Authz.requireAdmin(actor);
        } else {
            aclService.requireReadKb(kbId, actor);
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> row : evalRepo.listFailedSamples(page.size(), page.offset(), kbId)) {
            Map<String, Object> m = new LinkedHashMap<>(row);
            Object cits = row.get("citations_json");
            m.put("citations", cits == null ? List.of() : Json.toList(String.valueOf(cits)));
            items.add(m);
        }
        return PageResult.of(items, page, evalRepo.countFailedSamples(kbId));
    }

    public com.example.kb.common.PageResult<Map<String, Object>> listRuns(String kbId,
                                                                         com.example.kb.common.PageQuery page,
                                                                         Actor actor) {
        if (kbId == null || kbId.isBlank()) {
            Authz.requireAdmin(actor);
        } else {
            aclService.requireReadKb(kbId, actor);
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> row : evalRepo.listRunsByKb(kbId, page.size(), page.offset())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", row.get("id"));
            m.put("kbId", row.get("kb_id"));
            m.put("snapshotId", row.get("snapshot_id"));
            m.put("version", row.get("version"));
            m.put("evalSetVersion", row.get("eval_set_version"));
            m.put("gitCommit", row.get("git_commit"));
            m.put("baselineRunId", row.get("baseline_run_id"));
            m.put("status", row.get("status"));
            Object metrics = row.get("metrics_json");
            m.put("metrics", metrics == null ? null : Json.toMap(String.valueOf(metrics)));
            m.put("createdAt", row.get("created_at"));
            m.put("finishedAt", row.get("finished_at"));
            items.add(m);
        }
        return com.example.kb.common.PageResult.of(items, page, evalRepo.countRunsByKb(kbId));
    }

    public EvalQuestion updateQuestion(String id, EvalQuestion q, Actor actor) {
        EvalQuestion existing = evalRepo.findQuestion(id).orElseThrow(() ->
                new KbException(ErrorCode.RESOURCE_NOT_FOUND, "评测题不存在"));
        if (existing.kbId() == null) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "系统示例题只读，请在本知识空间题目中新增或编辑");
        }
        aclService.requireWriteKb(existing.kbId(), actor);
        if (q == null || q.query() == null || q.query().isBlank()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "评测题 query 不能为空");
        }
        String targetKb = existing.kbId();
        EvalQuestion updated = new EvalQuestion(id,
                q.version() == null || q.version().isBlank() ? existing.version() : q.version(),
                q.query().trim(),
                q.expectedChunkIds() == null ? existing.expectedChunkIds() : q.expectedChunkIds(),
                q.expectedDocIds() == null ? existing.expectedDocIds() : q.expectedDocIds(),
                q.expectedSnippet() == null ? existing.expectedSnippet() : q.expectedSnippet(),
                q.category() == null || q.category().isBlank() ? existing.category() : q.category().toUpperCase(),
                q.note() == null ? existing.note() : q.note(), targetKb);
        validateExpectations(targetKb, updated);
        evalRepo.insertQuestion(updated);
        return updated;
    }

    public Map<String, Object> deleteQuestion(String id, Actor actor) {
        EvalQuestion existing = evalRepo.findQuestion(id).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "评测题不存在"));
        if (existing.kbId() == null) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "系统示例题只读，不可删除");
        }
        aclService.requireWriteKb(existing.kbId(), actor);
        int rows = evalRepo.deleteQuestion(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deleted", rows > 0);
        out.put("id", id);
        return out;
    }

    public List<EvalQuestion> addQuestions(List<EvalQuestion> questions, String version, Actor actor) {
        return addQuestions(questions, version, null, actor);
    }

    @Transactional
    public List<EvalQuestion> addQuestions(List<EvalQuestion> questions, String version, String kbId, Actor actor) {
        if (questions == null || questions.isEmpty()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "评测题内容不能为空");
        }
        List<EvalQuestion> prepared = new ArrayList<>();
        String v = version == null || version.isBlank() ? props.getEval().getDefaultSetVersion() : version;
        for (EvalQuestion q : questions) {
            if (q == null || q.query() == null || q.query().isBlank()) {
                throw new KbException(ErrorCode.VALIDATION_FAILED, "评测题 query 不能为空");
            }
            String ownerKb = q.kbId() != null && !q.kbId().isBlank() ? q.kbId() : kbId;
            if (ownerKb == null || ownerKb.isBlank()) {
                Authz.requireAdmin(actor);
            } else {
                aclService.requireWriteKb(ownerKb, actor);
            }
            if (q.id() != null && !q.id().isBlank()) {
                EvalQuestion existing = evalRepo.findQuestion(q.id()).orElse(null);
                if (existing != null) {
                    if (existing.kbId() == null) {
                        throw new KbException(ErrorCode.VALIDATION_FAILED, "系统示例题只读，不可覆盖");
                    }
                    if (!existing.kbId().equals(ownerKb)) {
                        throw new KbException(ErrorCode.AUTH_FORBIDDEN, "评测题属于其他知识空间，不可覆盖");
                    }
                }
            }
            EvalQuestion toInsert = new EvalQuestion(q.id(), q.version() == null || q.version().isBlank() ? v : q.version(),
                    q.query().trim(), q.expectedChunkIds(), q.expectedDocIds(), q.expectedSnippet(),
                    q.category() == null ? "SEMANTIC" : q.category().toUpperCase(), q.note(),
                    ownerKb == null || ownerKb.isBlank() ? null : ownerKb);
            validateExpectations(toInsert.kbId(), toInsert);
            prepared.add(toInsert);
        }
        List<EvalQuestion> out = new ArrayList<>();
        for (EvalQuestion toInsert : prepared) {
            String id = evalRepo.insertQuestion(toInsert);
            out.add(new EvalQuestion(id, toInsert.version(), toInsert.query(), toInsert.expectedChunkIds(),
                    toInsert.expectedDocIds(), toInsert.expectedSnippet(), toInsert.category(), toInsert.note(), toInsert.kbId()));
        }
        return out;
    }

    /** 拒绝锚点无法解析到该知识库最新快照中可检索叶子分块的问题。 */
    private void validateExpectations(String kbId, EvalQuestion q) {
        if (kbId == null || kbId.isBlank()) {
            return;
        }
        Snapshot snapshot = authoringSnapshot(kbId);
        if (snapshot == null) {
            return;
        }
        Set<String> resolved = resolveExpected(snapshot, q);
        if (resolved.isEmpty()) {
            boolean hasSnippet = q.expectedSnippet() != null && !q.expectedSnippet().isBlank();
            String message = hasSnippet
                    ? "评测题期望片段未命中当前快照的可检索切片：请填写与原文一致的连续片段，或清空期望片段后使用已选期望切片"
                    : "评测题期望锚点无法解析到可检索切片：请选择当前快照中存在的文档，并勾选期望切片或填写期望片段";
            throw new KbException(ErrorCode.VALIDATION_FAILED, message);
        }
        if (resolved.size() > 50) {
            throw new KbException(ErrorCode.VALIDATION_FAILED,
                    "评测题期望切片过多（" + resolved.size() + " 个）：请填写更精确的期望片段（expectedSnippet）或直接勾选期望切片");
        }
    }

    public List<EvalQuestion> promoteFailedSamples(Actor actor) {
        return promoteFailedSamples(null, actor);
    }

    @Transactional
    public List<EvalQuestion> promoteFailedSamples(List<String> ids, Actor actor) {
        String version = props.getEval().getDefaultSetVersion();
        List<EvalQuestion> created = new ArrayList<>();
        for (Map<String, Object> sample : evalRepo.listUnpromotedSamples(ids)) {
            String query = str(sample.get("query"));
            if (query == null || query.isBlank()) {
                continue;
            }
            List<String> docIds = new ArrayList<>();
            String snippet = null;
            try {
                List<Object> citations = Json.toList(str(sample.get("citations_json")));
                for (Object o : citations) {
                    if (o instanceof Map<?, ?> m) {
                        Object docId = m.get("docId");
                        if (docId != null && !docIds.contains(String.valueOf(docId))) {
                            docIds.add(String.valueOf(docId));
                        }
                        if (snippet == null && m.get("quote") != null) {
                            snippet = String.valueOf(m.get("quote"));
                        }
                    }
                }
            } catch (Exception ignored) {
                // 没有可用的引用
            }
            if (snippet != null && snippet.length() > 80) {
                snippet = snippet.substring(0, 80);
            }
            String ownerKb = sample.get("kb_id") == null ? null : str(sample.get("kb_id"));
            if (ownerKb == null || ownerKb.isBlank()) {
                Authz.requireAdmin(actor);
            } else {
                aclService.requireWriteKb(ownerKb, actor);
            }
            EvalQuestion q = new EvalQuestion(null, version, query, List.of(), docIds, snippet, "SEMANTIC",
                    "promoted_from_failed_sample:" + sample.get("id"), ownerKb);
            validateExpectations(ownerKb, q);
            String id = evalRepo.insertQuestion(q);
            if (evalRepo.markSamplePromoted(str(sample.get("id")), id) == 0) {
                throw new KbException(ErrorCode.BUILD_STATE_INVALID, "失败样本已被提升，请刷新列表");
            }
            created.add(new EvalQuestion(id, version, query, List.of(), docIds, snippet, "SEMANTIC", q.note(), ownerKb));
        }
        return created;
    }

    // ---------- 出题辅助（推荐 / 锚点预览 / 大纲） ----------

    /** 可用于出题的最新已构建快照：优先选最新的、未清理/未构建中/未失败的快照。 */
    Snapshot authoringSnapshot(String kbId) {
        List<Snapshot> snapshots = builds.listSnapshotsByKb(kbId);
        if (snapshots != null) {
            for (Snapshot s : snapshots) {
                String status = s.status();
                if (status != null && !"PURGED".equals(status) && !"BUILDING".equals(status) && !"FAILED".equals(status)) {
                    return s;
                }
            }
        }
        return builds.latestValidSnapshot(kbId).orElse(null);
    }

    public Map<String, Object> previewQuestion(String kbId, EvalQuestion q, Actor actor) {
        if (kbId == null || kbId.isBlank()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "kbId 不能为空");
        }
        aclService.requireWriteKb(kbId, actor);
        Snapshot snapshot = authoringSnapshot(kbId);
        List<EvalQuestion> existing = evalRepo.listQuestionsByKb(kbId, null, 2000, 0);
        return previewQuestionWithSnapshot(kbId, snapshot, q, existing == null ? List.of() : existing);
    }

    public Map<String, Object> previewQuestions(String kbId, List<EvalQuestion> questions, Actor actor) {
        if (kbId == null || kbId.isBlank()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "kbId 不能为空");
        }
        aclService.requireWriteKb(kbId, actor);
        if (questions == null || questions.isEmpty()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "评测题内容不能为空");
        }
        Snapshot snapshot = authoringSnapshot(kbId);
        List<EvalQuestion> existing = evalRepo.listQuestionsByKb(kbId, null, 2000, 0);
        List<EvalQuestion> seen = new ArrayList<>(existing == null ? List.of() : existing);
        List<Map<String, Object>> items = new ArrayList<>();
        int validCount = 0;
        int errorCount = 0;
        int warningCount = 0;
        for (int i = 0; i < questions.size(); i++) {
            EvalQuestion q = questions.get(i);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("index", i);
            if (q == null) {
                Map<String, Object> empty = new LinkedHashMap<>();
                empty.put("valid", false);
                empty.put("errors", List.of("题目为空"));
                empty.put("warnings", List.of());
                empty.put("resolvedCount", 0);
                empty.put("resolvedChunkIds", List.of());
                empty.put("resolvedChunks", List.of());
                empty.put("snippetHitCount", 0);
                empty.put("otherDocs", List.of());
                empty.put("duplicateQuestionIds", List.of());
                item.put("query", null);
                item.putAll(empty);
            } else {
                Map<String, Object> preview = previewQuestionWithSnapshot(kbId, snapshot, q, seen);
                item.put("query", q.query());
                item.putAll(preview);
                if (q.query() != null && !q.query().isBlank()) {
                    seen.add(new EvalQuestion("__batch_" + i, q.version(), q.query(), q.expectedChunkIds(),
                            q.expectedDocIds(), q.expectedSnippet(), q.category(), q.note(), kbId));
                }
            }
            items.add(item);
            if (Boolean.TRUE.equals(item.get("valid"))) {
                validCount++;
            } else {
                errorCount++;
            }
            if (item.get("warnings") instanceof List<?> warnings && !warnings.isEmpty()) {
                warningCount++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("validCount", validCount);
        out.put("errorCount", errorCount);
        out.put("warningCount", warningCount);
        out.put("snapshotId", snapshot == null ? null : snapshot.id());
        return out;
    }

    private Map<String, Object> previewQuestionWithSnapshot(String kbId, Snapshot snapshot, EvalQuestion q,
                                                            List<EvalQuestion> existing) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        String query = q == null || q.query() == null ? "" : q.query().trim();
        if (query.isEmpty()) {
            errors.add("评测题 query 不能为空");
        }
        List<String> expectedDocIds = q == null || q.expectedDocIds() == null ? List.of() : q.expectedDocIds();
        List<String> expectedChunkIds = q == null || q.expectedChunkIds() == null ? List.of() : q.expectedChunkIds();
        String snippet = q == null || q.expectedSnippet() == null ? "" : q.expectedSnippet().trim();
        if (expectedDocIds.isEmpty() && expectedChunkIds.isEmpty()) {
            errors.add("请至少选择一个期望文档或期望切片");
        }
        Set<String> resolved = snapshot == null ? Set.of() : resolveExpected(snapshot, q);
        if (snapshot == null) {
            errors.add("该知识空间还没有可用快照，无法解析期望锚点");
        } else if (resolved.isEmpty() && (!expectedDocIds.isEmpty() || !expectedChunkIds.isEmpty())) {
            if (!snippet.isEmpty()) {
                errors.add("期望片段未命中当前快照的可检索切片：请填写与原文一致的连续片段，或清空期望片段后使用已选期望切片");
            } else {
                errors.add("期望锚点无法解析到可检索切片：请选择当前快照中存在的文档，并勾选期望切片或填写期望片段");
            }
        }
        if (resolved.size() > 50) {
            errors.add("期望切片过多（" + resolved.size() + " 个）：请填写更精确的期望片段或直接勾选期望切片");
        }
        String snippetNorm = normalizeSnippet(snippet);
        Map<String, String> titles = new LinkedHashMap<>();
        List<Map<String, Object>> resolvedChunks = new ArrayList<>();
        int snippetHitCount = 0;
        for (String id : resolved) {
            Chunk c = content.findChunk(id).orElse(null);
            if (c == null) {
                continue;
            }
            boolean matched = !snippetNorm.isEmpty() && normalizeSnippet(c.content()).contains(snippetNorm);
            if (matched) {
                snippetHitCount++;
            }
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("chunkId", c.id());
            view.put("documentId", c.documentId());
            view.put("docTitle", docTitle(titles, c.documentId()));
            view.put("ordinal", c.ordinal());
            view.put("content", c.content());
            view.put("sectionPath", c.sectionPath());
            view.put("pageNo", c.pageNo());
            view.put("matchedSnippet", matched);
            resolvedChunks.add(view);
        }
        List<Map<String, Object>> otherDocs = new ArrayList<>();
        if (snapshot != null && !snippetNorm.isEmpty()) {
            Map<String, String> docRev = snapshotIndexer.targetRevisions(snapshot);
            if (docRev != null) {
                for (Map.Entry<String, String> e : docRev.entrySet()) {
                    if (expectedDocIds.contains(e.getKey())) {
                        continue;
                    }
                    List<Chunk> hits = new ArrayList<>();
                    for (Chunk c : leafChunks(e.getValue())) {
                        if (normalizeSnippet(c.content()).contains(snippetNorm)) {
                            hits.add(c);
                        }
                    }
                    if (hits.isEmpty()) {
                        continue;
                    }
                    Map<String, Object> other = new LinkedHashMap<>();
                    other.put("documentId", e.getKey());
                    other.put("title", docTitle(titles, e.getKey()));
                    DocumentRecord doc = catalog.findDocument(e.getKey(), false).orElse(null);
                    other.put("sourceName", doc == null ? null : doc.sourceName());
                    other.put("matchedChunkCount", hits.size());
                    Set<String> sections = new LinkedHashSet<>();
                    for (Chunk c : hits) {
                        if (c.sectionPath() != null && !c.sectionPath().isBlank()) {
                            sections.add(c.sectionPath().trim());
                        }
                    }
                    other.put("sections", new ArrayList<>(sections).subList(0, Math.min(5, sections.size())));
                    otherDocs.add(other);
                }
            }
            if (!otherDocs.isEmpty()) {
                List<String> names = new ArrayList<>();
                for (Map<String, Object> other : otherDocs) {
                    names.add(String.valueOf(other.get("title")));
                }
                warnings.add("期望片段还出现在其他文档：" + String.join("、", names)
                        + "。如果这些文档也包含正确答案，请一并加入期望文档，避免合法引用被误判。");
            }
        }
        List<String> duplicateIds = new ArrayList<>();
        String normQuery = normalizeQuery(query);
        if (!normQuery.isEmpty() && existing != null) {
            for (EvalQuestion e : existing) {
                if (e == null || (q != null && q.id() != null && q.id().equals(e.id()))) {
                    continue;
                }
                if (normQuery.equals(normalizeQuery(e.query()))) {
                    duplicateIds.add(e.id());
                }
            }
            if (!duplicateIds.isEmpty()) {
                warnings.add("发现重复问题：" + String.join(", ", duplicateIds));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("valid", errors.isEmpty());
        out.put("errors", errors);
        out.put("warnings", warnings);
        out.put("resolvedCount", resolved.size());
        out.put("resolvedChunkIds", new ArrayList<>(resolved));
        out.put("resolvedChunks", resolvedChunks);
        out.put("snippetHitCount", snippetHitCount);
        out.put("otherDocs", otherDocs);
        out.put("duplicateQuestionIds", duplicateIds);
        return out;
    }

    public List<Map<String, Object>> suggestChunks(String kbId, String query, String docId, String keyword,
                                                   String sectionPath, Integer topK, Actor actor) {
        if (kbId == null || kbId.isBlank()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "kbId 不能为空");
        }
        aclService.requireReadKb(kbId, actor);
        Snapshot snapshot = authoringSnapshot(kbId);
        if (snapshot == null) {
            return List.of();
        }
        int limit = topK == null ? 10 : Math.max(1, Math.min(50, topK));
        String q = query == null ? "" : query.trim();
        String kw = keyword == null ? "" : keyword.trim();
        String doc = docId == null ? "" : docId.trim();
        Map<String, String> docRev = snapshotIndexer.targetRevisions(snapshot);
        if (docRev == null) {
            docRev = Map.of();
        }
        Map<String, String> titles = new LinkedHashMap<>();
        if (!doc.isEmpty() && q.isEmpty()) {
            String rev = docRev.get(doc);
            if (rev == null) {
                return List.of();
            }
            return localSuggest(List.of(doc), docRev, kw, sectionPath, limit, titles);
        }
        String effectiveQuery = !q.isEmpty() ? q : kw;
        if (!effectiveQuery.isEmpty()) {
            try {
                SearchOutcome outcome = retrievalService.searchOnSnapshot(kbId, snapshot.id(), effectiveQuery,
                        Math.min(50, Math.max(limit, 10)), actor);
                List<Map<String, Object>> out = new ArrayList<>();
                if (outcome != null && outcome.candidates() != null) {
                    for (Candidate c : outcome.candidates()) {
                        if (!doc.isEmpty() && !doc.equals(c.documentId())) {
                            continue;
                        }
                        if (!sectionMatches(sectionPath, c.sectionPath())) {
                            continue;
                        }
                        out.add(suggestion(c, docTitle(titles, c.documentId()), c.sortScore(), c.exactMatch(), "retrieval"));
                        if (out.size() >= limit) {
                            break;
                        }
                    }
                }
                if (!out.isEmpty()) {
                    return out;
                }
            } catch (RuntimeException e) {
                log.warn("eval chunk suggestion retrieval failed kbId={} error={}", kbId, e.getMessage());
            }
        }
        if (effectiveQuery.isEmpty() && doc.isEmpty()) {
            return List.of();
        }
        List<String> docIds = new ArrayList<>();
        if (!doc.isEmpty()) {
            docIds.add(doc);
        } else {
            docIds.addAll(docRev.keySet());
        }
        return localSuggest(docIds, docRev, effectiveQuery, sectionPath, limit, titles);
    }

    private List<Map<String, Object>> localSuggest(List<String> docIds, Map<String, String> docRev, String needle,
                                                   String sectionPath, int limit, Map<String, String> titles) {
        String lower = needle == null ? "" : needle.trim().toLowerCase();
        List<Map<String, Object>> out = new ArrayList<>();
        for (String docId : docIds) {
            String rev = docRev.get(docId);
            if (rev == null) {
                continue;
            }
            List<Chunk> leaves = new ArrayList<>(leafChunks(rev));
            leaves.sort(Comparator.comparingInt(Chunk::ordinal));
            for (Chunk c : leaves) {
                if (!sectionMatches(sectionPath, c.sectionPath())) {
                    continue;
                }
                if (!lower.isEmpty()) {
                    boolean hit = c.content() != null && c.content().toLowerCase().contains(lower);
                    if (!hit && c.sectionPath() != null) {
                        hit = c.sectionPath().toLowerCase().contains(lower);
                    }
                    if (!hit) {
                        continue;
                    }
                }
                out.add(suggestion(c, docTitle(titles, docId)));
                if (out.size() >= limit) {
                    return out;
                }
            }
        }
        return out;
    }

    private Map<String, Object> suggestion(Candidate c, String docTitle, double score, boolean exact, String source) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("chunkId", c.chunkId());
        m.put("documentId", c.documentId());
        m.put("docTitle", docTitle);
        m.put("ordinal", c.ordinal());
        m.put("content", c.content());
        m.put("sectionPath", c.sectionPath());
        m.put("pageNo", c.pageNo());
        m.put("parentChunkId", c.parentChunkId());
        m.put("score", score);
        m.put("exactMatch", exact);
        m.put("source", source);
        return m;
    }

    private Map<String, Object> suggestion(Chunk c, String docTitle) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("chunkId", c.id());
        m.put("documentId", c.documentId());
        m.put("docTitle", docTitle);
        m.put("ordinal", c.ordinal());
        m.put("content", c.content());
        m.put("sectionPath", c.sectionPath());
        m.put("pageNo", c.pageNo());
        m.put("parentChunkId", c.parentChunkId());
        m.put("score", 0.0);
        m.put("exactMatch", false);
        m.put("source", "browse");
        return m;
    }

    public Map<String, Object> outline(String kbId, Actor actor) {
        if (kbId == null || kbId.isBlank()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "kbId 不能为空");
        }
        aclService.requireReadKb(kbId, actor);
        Snapshot snapshot = authoringSnapshot(kbId);
        List<Map<String, Object>> docs = new ArrayList<>();
        if (snapshot != null) {
            Map<String, String> docRev = snapshotIndexer.targetRevisions(snapshot);
            if (docRev != null) {
                Map<String, String> titles = new LinkedHashMap<>();
                for (Map.Entry<String, String> e : docRev.entrySet()) {
                    String docId = e.getKey();
                    DocumentRecord doc = catalog.findDocument(docId, false).orElse(null);
                    if (doc == null) {
                        continue;
                    }
                    List<Chunk> leaves = new ArrayList<>(leafChunks(e.getValue()));
                    leaves.sort(Comparator.comparingInt(Chunk::ordinal));
                    Map<String, List<Chunk>> bySection = new LinkedHashMap<>();
                    for (Chunk c : leaves) {
                        String key = c.sectionPath() == null ? "" : c.sectionPath().trim();
                        bySection.computeIfAbsent(key, k -> new ArrayList<>()).add(c);
                    }
                    List<Map<String, Object>> sections = new ArrayList<>();
                    for (Map.Entry<String, List<Chunk>> se : bySection.entrySet()) {
                        List<Chunk> list = se.getValue();
                        Chunk first = list.get(0);
                        List<String> ids = new ArrayList<>();
                        for (Chunk c : list) {
                            ids.add(c.id());
                        }
                        String sample = stripSectionPrefix(first.content());
                        if (sample.length() > 200) {
                            sample = sample.substring(0, 200) + "…";
                        }
                        Map<String, Object> sm = new LinkedHashMap<>();
                        sm.put("sectionPath", se.getKey());
                        sm.put("chunkCount", list.size());
                        sm.put("chunkIds", ids);
                        sm.put("pageNo", first.pageNo());
                        sm.put("ordinalStart", first.ordinal());
                        sm.put("sampleContent", sample);
                        sections.add(sm);
                    }
                    Map<String, Object> dm = new LinkedHashMap<>();
                    dm.put("docId", docId);
                    dm.put("title", docTitle(titles, docId));
                    dm.put("sourceName", doc.sourceName());
                    dm.put("revisionId", e.getValue());
                    dm.put("chunkCount", leaves.size());
                    dm.put("sectionCount", sections.size());
                    dm.put("sections", sections);
                    docs.add(dm);
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("snapshotId", snapshot == null ? null : snapshot.id());
        out.put("docs", docs);
        return out;
    }

    private String docTitle(Map<String, String> cache, String docId) {
        String cached = cache.get(docId);
        if (cached != null) {
            return cached;
        }
        DocumentRecord doc = catalog.findDocument(docId, false).orElse(null);
        String title = doc == null || doc.title() == null || doc.title().isBlank() ? docId : doc.title();
        cache.put(docId, title);
        return title;
    }

    private static String normalizeQuery(String q) {
        return q == null ? "" : q.trim().toLowerCase().replaceAll("\\s+", "");
    }

    private static String stripSectionPrefix(String content) {
        if (content == null) {
            return "";
        }
        return content.replaceFirst("^【[^】]*】\\s*", "").trim();
    }

    private static boolean sectionMatches(String selected, String actual) {
        if (selected == null) {
            return true;
        }
        String s = selected.trim();
        if (s.isEmpty()) {
            return actual == null || actual.isBlank();
        }
        if (actual == null) {
            return false;
        }
        String a = actual.trim();
        return a.equals(s) || a.startsWith(s + " > ");
    }

    // ---------- 辅助方法 ----------

    private String defaultSnapshotId(String kbId) {
        return builds.latestValidSnapshot(kbId).map(Snapshot::id).orElse(null);
    }

    private String findLatestBaseline(String kbId, String excludeRunId) {
        java.util.Optional<Map<String, Object>> preferred = evalRepo.findLatestGatePassedRun(kbId);
        if (preferred.isEmpty()) {
            preferred = evalRepo.findLatestSucceededRun(kbId);
        }
        return preferred
                .map(r -> str(r.get("id")))
                .filter(id -> excludeRunId == null || !excludeRunId.equals(id))
                .orElse(null);
    }

    /** revision 的叶子（建了索引的）分块：父分块会存下来，但不建索引也不参与检索。 */
    List<Chunk> leafChunks(String revisionId) {
        List<Chunk> all = content.findChunksByRevision(revisionId);
        Set<String> parentIds = new LinkedHashSet<>();
        for (Chunk c : all) {
            if (c.parentChunkId() != null) {
                parentIds.add(c.parentChunkId());
            }
        }
        List<Chunk> leaves = new ArrayList<>();
        for (Chunk c : all) {
            if (!parentIds.contains(c.id())) {
                leaves.add(c);
            }
        }
        return leaves;
    }

    /**
     * V-09 稳定锚点：只有 expected_doc_ids + expected_snippet 是打分依据，
     * 并且要对着快照里建了索引的叶子分块解析。expected_chunk_ids 只作为记录下来的元数据，
     * 不参与决定期望集合，避免过期的 chunk id 悄悄覆盖文档/片段锚点。
     */
    Set<String> resolveExpected(Snapshot snapshot, EvalQuestion q) {
        Map<String, String> docRev = snapshotIndexer.targetRevisions(snapshot);
        String snippetNorm = normalizeSnippet(q.expectedSnippet());
        LinkedHashSet<String> expected = new LinkedHashSet<>();
        if (q.expectedDocIds() == null || q.expectedDocIds().isEmpty()) {
            return expected;
        }
        List<Chunk> leaves = new ArrayList<>();
        for (String expectedDoc : q.expectedDocIds()) {
            String revId = docRev.get(expectedDoc);
            if (revId == null) {
                // 稳定锚点兜底：expected_doc_ids 可能是逻辑源文件名或标题
                revId = resolveLogicalDoc(expectedDoc, docRev);
            }
            if (revId == null) {
                continue;
            }
            leaves.addAll(leafChunks(revId));
        }
        if (!snippetNorm.isEmpty()) {
            for (Chunk c : leaves) {
                if (normalizeSnippet(c.content()).contains(snippetNorm)) {
                    expected.add(c.id());
                }
            }
            return expected;
        }
        if (q.expectedChunkIds() != null && !q.expectedChunkIds().isEmpty()) {
            Set<String> leafIds = new LinkedHashSet<>();
            Map<String, List<String>> childrenByParent = new LinkedHashMap<>();
            for (Chunk c : leaves) {
                leafIds.add(c.id());
                if (c.parentChunkId() != null) {
                    childrenByParent.computeIfAbsent(c.parentChunkId(), k -> new ArrayList<>()).add(c.id());
                }
            }
            for (String chunkId : q.expectedChunkIds()) {
                if (leafIds.contains(chunkId)) {
                    expected.add(chunkId);
                } else if (childrenByParent.containsKey(chunkId)) {
                    expected.addAll(childrenByParent.get(chunkId));
                }
            }
            return expected;
        }
        for (Chunk c : leaves) {
            expected.add(c.id());
        }
        return expected;
    }

    private String resolveLogicalDoc(String expectedDoc, Map<String, String> docRev) {
        for (Map.Entry<String, String> e : docRev.entrySet()) {
            var doc = catalog.findDocument(e.getKey(), false).orElse(null);
            if (doc == null) {
                continue;
            }
            if (expectedDoc.equalsIgnoreCase(doc.sourceName()) || expectedDoc.equals(doc.title())) {
                return e.getValue();
            }
        }
        return null;
    }

    private static boolean sectionWithinExpected(String sectionPath, Set<String> expectedSections) {
        if (sectionPath == null || sectionPath.isBlank()) {
            return false;
        }
        String actual = sectionPath.trim();
        for (String expected : expectedSections) {
            if (actual.equals(expected) || actual.startsWith(expected + " > ")) {
                return true;
            }
        }
        return false;
    }

    private boolean matchesExpectedDoc(String expectedDoc, String docId) {
        if (expectedDoc.equals(docId)) {
            return true;
        }
        var doc = catalog.findDocument(docId, false).orElse(null);
        return doc != null && (expectedDoc.equalsIgnoreCase(doc.sourceName()) || expectedDoc.equals(doc.title()));
    }

    /**
     * 忠实度 = 答案对所有被引用分块合并文本（并集）的直接词项覆盖率，
     * 不再沿用旧的 0.5 饱和给分。拒答记 0 分，空答案/拒答不可能抬高
     * groundedness；引用了但分块没解析出来的答案同样记 0 分。
     */
    double computeFaithfulness(GenerationService.QueryResponse resp) {
        if (resp.insufficientEvidence()) {
            return 0.0;
        }
        if (resp.citations() == null || resp.citations().isEmpty()) {
            return 0.0;
        }
        StringBuilder evidence = new StringBuilder();
        int resolved = 0;
        for (GenerationService.Citation c : resp.citations()) {
            Chunk chunk = content.findChunk(c.chunkId()).orElse(null);
            if (chunk == null || chunk.content() == null || chunk.content().isBlank()) {
                continue;
            }
            if (resolved > 0) {
                evidence.append('\n');
            }
            evidence.append(chunk.content());
            if (chunk.parentChunkId() != null) {
                Chunk parent = content.findChunk(chunk.parentChunkId()).orElse(null);
                if (parent != null && parent.content() != null && !parent.content().isBlank()) {
                    evidence.append('\n').append(parent.content());
                }
            }
            resolved++;
        }
        if (resolved == 0) {
            return 0.0;
        }
        String evidenceText = evidence.toString();
        double lexical = TextUtil.lexicalCoverage(resp.answer(), evidenceText);
        double unigram = TextUtil.unigramCoverage(resp.answer(), evidenceText);
        return Math.max(0.0, Math.min(1.0, Math.max(lexical, unigram)));
    }

    int[] citationStats(GenerationService.QueryResponse resp, Set<String> expected, EvalQuestion q) {
        int correct = 0;
        int total = 0;
        String snippetNorm = normalizeSnippet(q.expectedSnippet());
        Set<String> expectedSections = new LinkedHashSet<>();
        for (String expectedId : expected) {
            content.findChunk(expectedId).ifPresent(chunk -> {
                if (chunk.sectionPath() != null && !chunk.sectionPath().isBlank()) {
                    expectedSections.add(chunk.sectionPath().trim());
                }
            });
        }
        for (GenerationService.Citation c : resp.citations()) {
            total++;
            if (expected.contains(c.chunkId())) {
                correct++;
                continue;
            }
            boolean docMatch = false;
            if (q.expectedDocIds() != null) {
                for (String expectedDoc : q.expectedDocIds()) {
                    if (matchesExpectedDoc(expectedDoc, c.docId())) {
                        docMatch = true;
                        break;
                    }
                }
            }
            if (docMatch) {
                if (snippetNorm.isEmpty()) {
                    correct++;
                } else {
                    Chunk chunk = content.findChunk(c.chunkId()).orElse(null);
                    if (chunk != null && (normalizeSnippet(chunk.content()).contains(snippetNorm)
                            || sectionWithinExpected(chunk.sectionPath(), expectedSections))) {
                        correct++;
                    }
                }
            }
        }
        return new int[]{correct, total};
    }

    private Map<String, Object> annRecall(String kbId, Snapshot snapshot, List<EvalQuestion> questions, Actor owner, int k) {
        List<IndexEntry> entries = snapshotIndexer.loadEntries(kbId, snapshot.id());
        if (entries.isEmpty() || questions.isEmpty()) {
            Map<String, Object> rate = MetricsCalculator.rate(0, 0);
            rate.put("queries", 0);
            return rate;
        }
        int sample = Math.min(20, questions.size());
        int overlap = 0;
        int denom = 0;
        int kk = Math.min(k, entries.size());
        for (int i = 0; i < sample; i++) {
            String query = questions.get(i).query();
            float[] qv = embeddingModel.embed(query);
            List<SearchHit> annHits = vectorIndex.searchSnapshot(kbId, snapshot.id(), qv, List.of("USER:" + owner.userId()), Map.of(), kk);
            Set<String> annIds = new LinkedHashSet<>();
            for (SearchHit h : annHits) {
                annIds.add(h.chunkId());
            }
            List<IndexEntry> sorted = new ArrayList<>(entries);
            sorted.sort((a, b) -> Double.compare(cosine(qv, b.embedding()), cosine(qv, a.embedding())));
            for (int j = 0; j < kk && j < sorted.size(); j++) {
                denom++;
                if (annIds.contains(sorted.get(j).chunk().id())) {
                    overlap++;
                }
            }
        }
        Map<String, Object> rate = MetricsCalculator.rate(overlap, denom);
        rate.put("queries", sample);
        return rate;
    }

    private static double cosine(float[] a, float[] b) {
        if (a == null || b == null) {
            return 0;
        }
        int n = Math.min(a.length, b.length);
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < n; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        if (na == 0 || nb == 0) {
            return 0;
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }

    public Map<String, Object> parameterTable() {
        Map<String, Object> p = new LinkedHashMap<>();
        KbProperties.Retrieval r = props.getRetrieval();
        p.put("bm25TopK", r.getBm25TopK());
        p.put("denseTopK", r.getDenseTopK());
        p.put("graphTopK", r.getGraphTopK());
        p.put("fusionK", r.getFusionK());
        p.put("rerankTopN", r.getRerankTopN());
        p.put("finalTopK", r.getFinalTopK());
        p.put("pathTimeoutMs", r.getPathTimeoutMs());
        p.put("rewriteEnabled", r.isRewriteEnabled());
        p.put("hydeEnabled", r.isHydeEnabled());
        p.put("insufficientEvidenceThreshold", r.getInsufficientEvidenceThreshold());
        p.put("adjacentBlocks", props.getChunk().getAdjacentBlocks());
        p.put("windowTokens", props.getChunk().getWindowTokens());
        p.put("overlapRatio", props.getChunk().getOverlapRatio());
        p.put("maxTokens", props.getChunk().getMaxTokens());
        p.put("evalK", props.getEval().getK());
        p.put("minRecallAtK", props.getEval().getGate().getMinRecallAtK());
        p.put("minFaithfulness", props.getEval().getGate().getMinFaithfulness());
        p.put("minCitationAccuracy", props.getEval().getGate().getMinCitationAccuracy());
        return p;
    }

    private static Double rateValue(Object rate) {
        if (rate instanceof Map<?, ?> m && m.get("value") instanceof Number n) {
            return n.doubleValue();
        }
        return null;
    }

    private static String normalizeSnippet(String s) {
        if (s == null) {
            return "";
        }
        return s.toLowerCase().replaceAll("[\\s\\p{Punct}，。；：、（）【】《》“”‘’！？]", "");
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String gitCommit() {
        return System.getenv().getOrDefault("GIT_COMMIT",
                System.getenv().getOrDefault("KB_GIT_COMMIT",
                        System.getProperty("GIT_COMMIT",
                                System.getProperty("KB_GIT_COMMIT", "unknown"))));
    }

    // ---------- 性能证据（规范第 8 节） ----------

    private static Map<String, Object> latencyStats(List<Double> values) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("p50", MetricsCalculator.percentile(values, 50));
        out.put("p95", MetricsCalculator.percentile(values, 95));
        out.put("p99", MetricsCalculator.percentile(values, 99));
        out.put("avg", MetricsCalculator.mean(values));
        out.put("count", values.size());
        return out;
    }

    private static double asDouble(Object o) {
        return o instanceof Number n ? n.doubleValue() : 0.0;
    }

    /** 构建吞吐（页/小时），按整个构建任务（解析 -> 评测门禁）统计。 */
    private Map<String, Object> importThroughput(Snapshot snapshot) {
        Map<String, Object> out = new LinkedHashMap<>();
        int pages = 0;
        for (String revId : snapshotIndexer.targetRevisions(snapshot).values()) {
            DocumentRevision rev = catalog.findRevision(revId).orElse(null);
            if (rev != null) {
                pages += rev.pageCount() == null || rev.pageCount() < 1 ? 1 : rev.pageCount();
            }
        }
        double seconds = 0;
        BuildTask task = snapshot.buildTaskId() == null ? null : builds.findTask(snapshot.buildTaskId()).orElse(null);
        if (task != null && task.createdAt() != null && task.updatedAt() != null) {
            seconds = Math.max(0.0, (task.updatedAt().toEpochMilli() - task.createdAt().toEpochMilli()) / 1000.0);
        }
        if (seconds <= 0 && snapshot.createdAt() != null && snapshot.updatedAt() != null) {
            seconds = Math.max(0.0, (snapshot.updatedAt().toEpochMilli() - snapshot.createdAt().toEpochMilli()) / 1000.0);
        }
        double pagesPerHour = seconds > 0 ? pages * 3600.0 / seconds : 0.0;
        out.put("pages", pages);
        out.put("buildSeconds", seconds);
        out.put("pagesPerHour", pagesPerHour);
        out.put("targetPagesPerHour", 5000);
        out.put("passed", pagesPerHour >= 5000.0);
        out.put("note", "端到端构建吞吐（PARSE→EVAL，单实例），含评测闸门耗时");
        return out;
    }

    private Map<String, Object> testConditions(Snapshot snapshot) {
        Map<String, Object> c = new LinkedHashMap<>();
        Runtime rt = Runtime.getRuntime();
        c.put("runtime", System.getProperty("os.name") + " " + System.getProperty("os.arch") + ", "
                + rt.availableProcessors() + " CPUs, Java " + System.getProperty("java.version"));
        c.put("deployment", "单实例进程");
        Map<String, Object> models = new LinkedHashMap<>();
        models.put("generation", props.model("generation").versionTag());
        models.put("embedding", props.model("embedding").versionTag());
        models.put("rerank", props.model("rerank").versionTag());
        c.put("models", models);
        Map<String, Object> corpus = new LinkedHashMap<>();
        corpus.put("documents", snapshot.docCount());
        corpus.put("chunks", snapshot.chunkCount());
        corpus.put("evalQuestions", evalRepo.countQuestions(props.getEval().getDefaultSetVersion()));
        c.put("corpus", corpus);
        c.put("dependencies", "PostgreSQL+pgvector / Elasticsearch / Neo4j / Redis（docker-compose 或 Testcontainers 同机部署；"
                + "任一路不可用时检索降级并在 Trace 标注 degraded）");
        c.put("load", "评测集全量顺序执行，无并发压测；P99 为小样本估计值");
        return c;
    }
}
