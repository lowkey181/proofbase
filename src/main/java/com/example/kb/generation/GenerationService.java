package com.example.kb.generation;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.common.TextUtil;
import com.example.kb.common.TraceContext;
import com.example.kb.config.KbChatModel;
import com.example.kb.config.KbProperties;
import com.example.kb.observability.MetricsService;
import com.example.kb.retrieval.ContextAssembler;
import com.example.kb.retrieval.QueryRewriter;
import com.example.kb.retrieval.RetrievalService;
import com.example.kb.retrieval.SearchOutcome;
import com.example.kb.retrieval.TraceService;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;

/**
 * A-02/A-03/A-04/A-06/A-07 答案生成：组装 prompt、经 advisor 链调用 ChatClient、
 * 结构化输出校验与重试、引用回链、证据不足声明、客户端断开时取消的 SSE 流式输出，
 * 以及 query_log/trace/费用 的持久化。
 *
 * <p>多轮处理：先构建会话上下文再检索，这样后续问题可以改写成独立问题，
 * 上一轮引用的分块也能作为锚点带上。如果后续问题的答案仍被判定为证据不足，
 * 返回拒答前会做一轮检索自修复。</p>
 */
@Service
public class GenerationService {

    private static final Logger log = LoggerFactory.getLogger(GenerationService.class);
    public static final String INSUFFICIENT_TEXT = "证据不足，无法根据当前知识库回答该问题。";
    private static final String REASON_THRESHOLD = "THRESHOLD";
    private static final String REASON_MODEL = "MODEL";
    private static final int MAX_REPAIR_QUERY_HISTORY_CHARS = 240;

    private final KbProperties props;
    private final ChatClient chatClient;
    private final KbChatModel chatModel;
    private final RetrievalService retrievalService;
    private final PromptAssembler promptAssembler;
    private final AnswerValidator validator;
    private final TraceService traceService;
    private final ConversationService conversationService;
    private final MetricsService metrics;
    private final ExecutorService executor;

    public GenerationService(KbProperties props, ChatClient chatClient, KbChatModel chatModel,
                             RetrievalService retrievalService, PromptAssembler promptAssembler,
                             AnswerValidator validator, TraceService traceService,
                             ConversationService conversationService, MetricsService metrics, ExecutorService executor) {
        this.props = props;
        this.chatClient = chatClient;
        this.chatModel = chatModel;
        this.retrievalService = retrievalService;
        this.promptAssembler = promptAssembler;
        this.validator = validator;
        this.traceService = traceService;
        this.conversationService = conversationService;
        this.metrics = metrics;
        this.executor = executor;
    }

    public record Citation(int index, String chunkId, String docId, String title, Integer pageNo,
                           String sectionPath, String quote) {
    }

    public record QueryResponse(String answer, List<Citation> citations, boolean insufficientEvidence, String traceId,
                                String sessionId, String intent, boolean exactMatch, boolean degraded,
                                List<String> failedPaths, double latencyMs, Double firstTokenMs, int promptTokens,
                                int completionTokens, double cost, String model, List<Map<String, Object>> stages,
                                boolean cached, Double topScore, String insufficientReason) {
    }

    private record RepairContext(String kbId, Map<String, Object> filters, Integer topK, String historyText,
                                 List<String> anchorChunkIds) {
        boolean available() {
            return historyText != null && !historyText.isBlank();
        }
    }

    private record ModelCall(StructuredAnswer parsed, int retries, RuntimeException error,
                             com.example.kb.config.GenerationProvider.Output usage) {
    }

    public QueryResponse answer(String kbId, String query, String sessionId, Integer topK, Map<String, Object> filters, Actor actor) {
        long start = System.nanoTime();
        validateQuery(query);
        String conversationId = conversationService.ensureConversation(sessionId, kbId == null ? "multi" : kbId, actor);
        ConversationService.ConversationContext ctx = conversationService.buildContext(conversationId);
        List<String> anchors = extractAnchorChunkIds(ctx);
        SearchOutcome retrieval = retrievalService.search(kbId, query, filters, topK, actor, ctx.historyText(), anchors);
        RepairContext repair = new RepairContext(kbId, filters, topK, ctx.historyText(), anchors);
        return generate(retrieval, query, conversationId, ctx, actor, true, start, repair);
    }

    /** 评测辅助：直接用指定快照作答（不写会话记录）。 */
    public QueryResponse answerForSnapshot(String kbId, String snapshotId, String query, Actor actor) {
        long start = System.nanoTime();
        SearchOutcome retrieval = retrievalService.searchOnSnapshot(kbId, snapshotId, query, null, actor);
        return generate(retrieval, query, null, emptyContext(), actor, false, start, null);
    }

    /** 评测辅助：基于已执行完的检索结果生成答案。 */
    public QueryResponse answerForOutcome(SearchOutcome retrieval, String query, Actor actor) {
        long start = System.nanoTime();
        return generate(retrieval, query, null, emptyContext(), actor, false, start, null);
    }

    private static ConversationService.ConversationContext emptyContext() {
        return new ConversationService.ConversationContext(null, "", Map.of(), List.of(), false);
    }

    private QueryResponse generate(SearchOutcome retrieval, String query, String conversationId,
                                   ConversationService.ConversationContext ctx, Actor actor,
                                   boolean persistConversation, long start, RepairContext repair) {
        String traceId = retrieval.traceId();
        String historyText = ctx == null ? "" : ctx.historyText();
        String genTag = props.model("generation").versionTag();
        PromptAssembler.Prompt prompt = promptAssembler.assemble(query.trim(), retrieval.assembled(), historyText);
        double topScore = topScore(retrieval);
        boolean thresholdInsufficient = thresholdInsufficient(retrieval, topScore);
        boolean repairAttempted = false;
        if (thresholdInsufficient && repair != null && repair.available()) {
            SearchOutcome repaired = repairRetrieval(retrieval, query, repair, actor);
            if (repaired != null) {
                retrieval = repaired;
                repairAttempted = true;
                prompt = promptAssembler.assemble(query.trim(), retrieval.assembled(), historyText);
                topScore = topScore(retrieval);
                thresholdInsufficient = thresholdInsufficient(retrieval, topScore);
            }
        }
        traceService.savePrompt(traceId, prompt.system(), prompt.user());
        List<String> modelNames = new ArrayList<>(retrieval.modelNames());
        modelNames.add(genTag);

        String answerText;
        List<Integer> citationNos = List.of();
        boolean answerInsufficient = thresholdInsufficient;
        String insufficientReason = thresholdInsufficient ? REASON_THRESHOLD : null;
        int promptTokens = 0;
        int completionTokens = 0;
        double cost = 0.0;
        int retries = 0;
        if (thresholdInsufficient) {
            answerText = INSUFFICIENT_TEXT;
            metrics.increment("kb_insufficient_answers_total");
        } else {
            ModelCall call = callStructured(prompt, retrieval.assembled().size());
            retries = call.retries();
            if (call.parsed() == null) {
                throwGenerationFailure(traceId, call, modelNames, retrieval, start);
            }
            StructuredAnswer parsed = call.parsed();
            boolean parsedInsufficient = parsed.insufficientEvidence() || parsed.citations().isEmpty();
            if (parsedInsufficient && !repairAttempted && repair != null && repair.available()) {
                SearchOutcome repaired = repairRetrieval(retrieval, query, repair, actor);
                if (repaired != null && !thresholdInsufficient(repaired, topScore(repaired))) {
                    PromptAssembler.Prompt repairedPrompt = promptAssembler.assemble(query.trim(), repaired.assembled(), historyText);
                    ModelCall repairedCall = callStructured(repairedPrompt, repaired.assembled().size());
                    if (repairedCall.parsed() != null) {
                        retrieval = repaired;
                        prompt = repairedPrompt;
                        parsed = repairedCall.parsed();
                        retries += repairedCall.retries();
                        topScore = topScore(retrieval);
                        modelNames = new ArrayList<>(retrieval.modelNames());
                        modelNames.add(genTag);
                        traceService.savePrompt(traceId, prompt.system(), prompt.user());
                        parsedInsufficient = parsed.insufficientEvidence() || parsed.citations().isEmpty();
                    }
                }
            }
            answerText = parsed.answer();
            citationNos = parsed.citations();
            answerInsufficient = parsedInsufficient;
            if (answerInsufficient) {
                answerText = stripCitationMarkers(answerText);
                insufficientReason = REASON_MODEL;
                metrics.increment("kb_insufficient_answers_total");
            }
            promptTokens = TextUtil.estimateTokens(prompt.system()) + TextUtil.estimateTokens(prompt.user());
            completionTokens = TextUtil.estimateTokens(answerText) + 16;
            cost = cost(promptTokens, completionTokens);
        }
        List<Citation> citations = buildCitations(citationNos, retrieval.assembled(), answerInsufficient);
        List<String> citedIds = new ArrayList<>();
        for (Citation c : citations) {
            citedIds.add(c.chunkId());
        }
        double latencyMs = elapsedMs(start);
        Map<String, Object> answerJson = new LinkedHashMap<>();
        answerJson.put("answer", answerText);
        answerJson.put("citations", citations);
        answerJson.put("insufficientEvidence", answerInsufficient);
        answerJson.put("retries", retries);
        if (insufficientReason != null) {
            answerJson.put("insufficientReason", insufficientReason);
        }
        traceService.saveAnswer(traceId, answerJson, citedIds, modelNames, promptTokens, completionTokens, cost, latencyMs,
                null, retrieval.degraded(), retrieval.exactMatch());
        metrics.recordAnswerLatency(Duration.ofMillis((long) latencyMs));
        metrics.increment("kb_queries_total");
        if (persistConversation) {
            conversationService.appendTurn(conversationId, query, answerText, citations, answerInsufficient);
        }
        return new QueryResponse(answerText, citations, answerInsufficient, traceId, conversationId, retrieval.intent(),
                retrieval.exactMatch(), retrieval.degraded(), retrieval.failedPaths(), latencyMs, null, promptTokens,
                completionTokens, cost, genTag, retrieval.stages(), retrieval.cached(), topScore, insufficientReason);
    }

    public SseEmitter stream(String kbId, String query, String sessionId, Integer topK, Map<String, Object> filters, Actor actor) {
        String traceId = TraceContext.traceId();
        long streamTimeout = props.model("generation").getStreamTimeout() == null
                ? Duration.ofMinutes(5).toMillis() : props.model("generation").getStreamTimeout().toMillis();
        SseEmitter emitter = new SseEmitter(Math.max(120_000L, streamTimeout + 30_000L));
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicReference<Disposable> subscription = new AtomicReference<>();
        emitter.onCompletion(() -> {
            cancelled.set(true);
            dispose(subscription);
        });
        emitter.onTimeout(() -> {
            cancelled.set(true);
            dispose(subscription);
            emitter.complete();
        });
        emitter.onError(e -> {
            cancelled.set(true);
            dispose(subscription);
        });
        executor.submit(() -> {
            TraceContext.setTraceId(traceId);
            TraceContext.setActor(actor);
            long start = System.nanoTime();
            try {
                validateQuery(query);
                String conversationId = conversationService.ensureConversation(sessionId, kbId == null ? "multi" : kbId, actor);
                ConversationService.ConversationContext ctx = conversationService.buildContext(conversationId);
                String historyText = ctx.historyText();
                List<String> anchors = extractAnchorChunkIds(ctx);
                SearchOutcome retrieval = retrievalService.search(kbId, query, filters, topK, actor, historyText, anchors);
                RepairContext repair = new RepairContext(kbId, filters, topK, historyText, anchors);
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("traceId", traceId);
                meta.put("intent", retrieval.intent());
                meta.put("exactMatch", retrieval.exactMatch());
                meta.put("degraded", retrieval.degraded());
                meta.put("failedPaths", retrieval.failedPaths());
                meta.put("sessionId", conversationId);
                meta.put("cached", retrieval.cached());
                long firstByteMs = elapsedMs(start);
                if (!send(emitter, "meta", meta, cancelled)) {
                    return;
                }
                String genTag = props.model("generation").versionTag();
                PromptAssembler.Prompt prompt = promptAssembler.assemble(query.trim(), retrieval.assembled(), historyText);
                double topScore = topScore(retrieval);
                boolean thresholdInsufficient = thresholdInsufficient(retrieval, topScore);
                boolean repairAttempted = false;
                if (thresholdInsufficient && repair.available()) {
                    SearchOutcome repaired = repairRetrieval(retrieval, query, repair, actor);
                    if (repaired != null) {
                        retrieval = repaired;
                        repairAttempted = true;
                        prompt = promptAssembler.assemble(query.trim(), retrieval.assembled(), historyText);
                        topScore = topScore(retrieval);
                        thresholdInsufficient = thresholdInsufficient(retrieval, topScore);
                    }
                }
                traceService.savePrompt(traceId, prompt.system(), prompt.user());
                List<String> modelNames = new ArrayList<>(retrieval.modelNames());
                modelNames.add(genTag);
                if (thresholdInsufficient) {
                    long firstDeltaMs = elapsedMs(start);
                    if (!send(emitter, "delta", Map.of("delta", INSUFFICIENT_TEXT), cancelled)) {
                        return;
                    }
                    Map<String, Object> answerJson = new LinkedHashMap<>();
                    answerJson.put("answer", INSUFFICIENT_TEXT);
                    answerJson.put("citations", List.of());
                    answerJson.put("insufficientEvidence", true);
                    answerJson.put("insufficientReason", REASON_THRESHOLD);
                    traceService.saveAnswer(traceId, answerJson, List.of(), modelNames, 0, 0, 0.0, elapsedMs(start),
                            (double) firstDeltaMs, retrieval.degraded(), retrieval.exactMatch());
                    metrics.recordFirstToken(Duration.ofMillis(firstDeltaMs));
                    metrics.recordAnswerLatency(Duration.ofMillis(elapsedMs(start)));
                    metrics.increment("kb_queries_total");
                    metrics.increment("kb_insufficient_answers_total");
                    conversationService.appendTurn(conversationId, query, INSUFFICIENT_TEXT, List.of(), true);
                    Map<String, Object> done = new LinkedHashMap<>();
                    done.put("traceId", traceId);
                    done.put("answer", INSUFFICIENT_TEXT);
                    done.put("citations", List.of());
                    done.put("insufficientEvidence", true);
                    done.put("insufficientReason", REASON_THRESHOLD);
                    done.put("tokens", 0);
                    done.put("promptTokens", 0);
                    done.put("completionTokens", 0);
                    done.put("usageEstimated", true);
                    done.put("latencyMs", elapsedMs(start));
                    done.put("firstByteMs", firstByteMs);
                    done.put("firstDeltaMs", firstDeltaMs);
                    done.put("firstTokenMs", firstDeltaMs);
                    send(emitter, "done", done, cancelled);
                    emitter.complete();
                    return;
                }
                // 每一轮都实时流式推 token（answer 字段从 JSON 流里增量解码）。
                CountDownLatch latch = new CountDownLatch(1);
                AtomicReference<Throwable> errorRef = new AtomicReference<>();
                AtomicLong firstDelta = new AtomicLong(0);
                AtomicInteger sentAnswerLength = new AtomicInteger(0);
                StringBuilder full = new StringBuilder();
                Disposable d = chatModel.stream(new Prompt(List.of(new SystemMessage(prompt.system()), new UserMessage(prompt.user()))))
                        .subscribe(resp -> {
                            if (cancelled.get()) {
                                return;
                            }
                            String delta = resp.getResult() == null ? null : resp.getResult().getOutput().getText();
                            if (delta == null || delta.isEmpty()) {
                                return;
                            }
                            full.append(delta);
                            // 模型流式输出的是 JSON 信封 {"answer":"...","citations":[...],...}。
                            // 解码不完整的 answer 字符串，只把新增字符转发给客户端。
                            String partialAnswer = extractPartialAnswer(full.toString());
                            if (partialAnswer != null) {
                                int already = sentAnswerLength.get();
                                if (partialAnswer.length() > already) {
                                    String chunk = partialAnswer.substring(already);
                                    sentAnswerLength.set(partialAnswer.length());
                                    firstDelta.compareAndSet(0, elapsedMs(start));
                                    send(emitter, "delta", Map.of("delta", chunk), cancelled);
                                }
                            }
                        }, err -> {
                            errorRef.set(err);
                            latch.countDown();
                        }, latch::countDown);
                subscription.set(d);
                long streamTimeoutMs = props.model("generation").getStreamTimeout() == null
                        ? Duration.ofMinutes(5).toMillis() : props.model("generation").getStreamTimeout().toMillis();
                if (!latch.await(streamTimeoutMs + 10_000L, TimeUnit.MILLISECONDS)) {
                    d.dispose();
                    throw new IllegalStateException("stream timed out");
                }
                if (cancelled.get()) {
                    return; // 客户端已断开：下游取消，线程释放
                }
                if (errorRef.get() != null) {
                    traceService.saveAnswer(traceId, Map.of("error", ErrorCode.MODEL_UNAVAILABLE.name()), List.of(),
                            modelNames, 0, 0, 0.0, elapsedMs(start), (double) firstDelta.get(), retrieval.degraded(),
                            retrieval.exactMatch());
                    sendError(emitter, cancelled, ErrorCode.MODEL_UNAVAILABLE, errorRef.get().getMessage());
                    return;
                }
                com.example.kb.config.GenerationProvider.Output streamUsage = chatModel.takeUsage(traceId);
                com.example.kb.config.GenerationProvider.Output syncUsage = null;
                StructuredAnswer parsed;
                boolean formatRepaired = false;
                try {
                    parsed = validator.parse(full.toString(), retrieval.assembled().size());
                } catch (AnswerValidator.FormatInvalidException fe) {
                    metrics.increment(MetricsService.FORMAT_RETRIES);
                    // 流式输出格式不合法：用非流式的结构化调用修复（带格式重试），
                    // 然后替换客户端气泡；流本身不重试。
                    ModelCall repaired = callStructured(prompt, retrieval.assembled().size());
                    if (repaired.parsed() == null) {
                        traceService.saveAnswer(traceId, Map.of("error", ErrorCode.GENERATION_FORMAT_INVALID.name()), List.of(),
                                modelNames, 0, 0, 0.0, elapsedMs(start), (double) firstDelta.get(), retrieval.degraded(),
                                retrieval.exactMatch());
                        sendError(emitter, cancelled, ErrorCode.GENERATION_FORMAT_INVALID, fe.getMessage());
                        return;
                    }
                    parsed = repaired.parsed();
                    syncUsage = repaired.usage();
                    formatRepaired = true;
                }
                boolean answerInsufficient = parsed.insufficientEvidence() || parsed.citations().isEmpty();
                boolean replaced = formatRepaired;
                if (answerInsufficient && !repairAttempted && repair.available()) {
                    SearchOutcome repaired = repairRetrieval(retrieval, query, repair, actor);
                    if (repaired != null && !thresholdInsufficient(repaired, topScore(repaired))) {
                        PromptAssembler.Prompt repairedPrompt = promptAssembler.assemble(query.trim(), repaired.assembled(), historyText);
                        ModelCall repairedCall = callStructured(repairedPrompt, repaired.assembled().size());
                        if (repairedCall.parsed() != null) {
                            retrieval = repaired;
                            prompt = repairedPrompt;
                            parsed = repairedCall.parsed();
                            syncUsage = repairedCall.usage();
                            topScore = topScore(retrieval);
                            modelNames = new ArrayList<>(retrieval.modelNames());
                            modelNames.add(genTag);
                            traceService.savePrompt(traceId, prompt.system(), prompt.user());
                            answerInsufficient = parsed.insufficientEvidence() || parsed.citations().isEmpty();
                            replaced = true;
                        }
                    }
                }
                String answerText = parsed.answer();
                if (answerInsufficient) {
                    answerText = stripCitationMarkers(answerText);
                }
                List<Integer> citationNos = answerInsufficient ? List.of() : parsed.citations();
                List<Citation> citations = buildCitations(citationNos, retrieval.assembled(), answerInsufficient);
                if (replaced) {
                    // 流式那一遍格式不对或证据不足时，替换客户端气泡。
                    if (!send(emitter, "replace", Map.of("answer", answerText), cancelled)) {
                        return;
                    }
                }
                for (Citation c : citations) {
                    if (!send(emitter, "citation", c, cancelled)) {
                        return;
                    }
                }
                com.example.kb.config.GenerationProvider.Output usage = syncUsage != null ? syncUsage : streamUsage;
                int promptTokens;
                int completionTokens;
                boolean usageEstimated;
                if (usage != null && usage.promptTokens() > 0 && usage.completionTokens() > 0) {
                    promptTokens = usage.promptTokens();
                    completionTokens = usage.completionTokens();
                    usageEstimated = usage.estimated();
                } else {
                    promptTokens = TextUtil.estimateTokens(prompt.system()) + TextUtil.estimateTokens(prompt.user());
                    completionTokens = TextUtil.estimateTokens(answerText) + 16;
                    usageEstimated = true;
                }
                double cost = cost(promptTokens, completionTokens);
                long latencyMs = elapsedMs(start);
                double firstDeltaMs = firstDelta.get() == 0 ? latencyMs : firstDelta.get();
                List<String> citedIds = new ArrayList<>();
                for (Citation c : citations) {
                    citedIds.add(c.chunkId());
                }
                Map<String, Object> answerJson = new LinkedHashMap<>();
                answerJson.put("answer", answerText);
                answerJson.put("citations", citations);
                answerJson.put("insufficientEvidence", answerInsufficient);
                answerJson.put("usageEstimated", usageEstimated);
                if (answerInsufficient) {
                    answerJson.put("insufficientReason", REASON_MODEL);
                }
                traceService.saveAnswer(traceId, answerJson, citedIds, modelNames, promptTokens, completionTokens, cost,
                        latencyMs, firstDeltaMs, retrieval.degraded(), retrieval.exactMatch());
                metrics.recordFirstToken(Duration.ofMillis((long) firstDeltaMs));
                metrics.recordAnswerLatency(Duration.ofMillis(latencyMs));
                metrics.increment("kb_queries_total");
                if (answerInsufficient) {
                    metrics.increment("kb_insufficient_answers_total");
                }
                conversationService.appendTurn(conversationId, query, answerText, citations, answerInsufficient);
                Map<String, Object> done = new LinkedHashMap<>();
                done.put("traceId", traceId);
                done.put("answer", answerText);
                done.put("citations", citationNos);
                done.put("insufficientEvidence", answerInsufficient);
                if (answerInsufficient) {
                    done.put("insufficientReason", REASON_MODEL);
                }
                done.put("tokens", promptTokens + completionTokens);
                done.put("promptTokens", promptTokens);
                done.put("completionTokens", completionTokens);
                done.put("usageEstimated", usageEstimated);
                done.put("latencyMs", latencyMs);
                done.put("firstByteMs", firstByteMs);
                done.put("firstDeltaMs", firstDeltaMs);
                done.put("firstTokenMs", firstDeltaMs);
                send(emitter, "done", done, cancelled);
                emitter.complete();
            } catch (KbException e) {
                if (!cancelled.get()) {
                    sendError(emitter, cancelled, e.code(), e.getMessage());
                }
            } catch (Exception e) {
                if (!cancelled.get()) {
                    sendError(emitter, cancelled, ErrorCode.INTERNAL_ERROR, e.getMessage());
                }
            } finally {
                TraceContext.clear();
            }
        });
        return emitter;
    }

    private void validateQuery(String query) {
        if (query == null || query.isBlank()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "query 不能为空");
        }
        if (query.length() > props.getRetrieval().getMaxQueryLength()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "query 过长");
        }
    }

    private static double topScore(SearchOutcome retrieval) {
        return retrieval == null || retrieval.assembled() == null || retrieval.assembled().isEmpty()
                ? 0.0 : retrieval.assembled().get(0).score();
    }

    private boolean thresholdInsufficient(SearchOutcome retrieval, double topScore) {
        return retrieval == null || retrieval.assembled() == null || retrieval.assembled().isEmpty()
                || topScore < props.getRetrieval().getInsufficientEvidenceThreshold();
    }

    private ModelCall callStructured(PromptAssembler.Prompt prompt, int evidenceCount) {
        int retries = 0;
        RuntimeException lastError = null;
        int maxAttempts = 1 + Math.max(0, props.getEval().getFormatRetries());
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                ChatResponse resp = chatClient.prompt().system(prompt.system()).user(prompt.user()).call().chatResponse();
                String content = resp.getResult().getOutput().getText();
                StructuredAnswer parsed = validator.parse(content, evidenceCount);
                com.example.kb.config.GenerationProvider.Output usage = chatModel.takeUsage(TraceContext.traceId());
                return new ModelCall(parsed, retries, null, usage);
            } catch (AnswerValidator.FormatInvalidException fe) {
                lastError = fe;
                retries++;
                metrics.increment(MetricsService.FORMAT_RETRIES);
            } catch (RuntimeException e) {
                lastError = e;
                break;
            }
        }
        return new ModelCall(null, retries, lastError, null);
    }

    private void throwGenerationFailure(String traceId, ModelCall call, List<String> modelNames,
                                        SearchOutcome retrieval, long start) {
        RuntimeException lastError = call.error();
        ErrorCode code = lastError instanceof AnswerValidator.FormatInvalidException
                ? ErrorCode.GENERATION_FORMAT_INVALID : ErrorCode.MODEL_UNAVAILABLE;
        Map<String, Object> errAnswer = new LinkedHashMap<>();
        errAnswer.put("error", code.name());
        errAnswer.put("message", lastError == null ? null : lastError.getMessage());
        errAnswer.put("retries", call.retries());
        double failLatency = elapsedMs(start);
        traceService.saveAnswer(traceId, errAnswer, List.of(), modelNames, 0, 0, 0.0, failLatency, null,
                retrieval.degraded(), retrieval.exactMatch());
        throw new KbException(code, code == ErrorCode.GENERATION_FORMAT_INVALID
                ? ErrorCode.GENERATION_FORMAT_INVALID.defaultMessage() + "（重试 " + call.retries() + " 次）"
                : ErrorCode.MODEL_UNAVAILABLE.defaultMessage());
    }

    private void sendModelFailure(SseEmitter emitter, AtomicBoolean cancelled, String traceId, ModelCall call,
                                  List<String> modelNames, SearchOutcome retrieval, long start) {
        RuntimeException lastError = call.error();
        ErrorCode code = lastError instanceof AnswerValidator.FormatInvalidException
                ? ErrorCode.GENERATION_FORMAT_INVALID : ErrorCode.MODEL_UNAVAILABLE;
        sendError(emitter, cancelled, code, lastError == null ? code.defaultMessage() : lastError.getMessage());
        traceService.saveAnswer(traceId, Map.of("error", code.name()), List.of(), modelNames, 0, 0, 0.0,
                elapsedMs(start), null, retrieval.degraded(), retrieval.exactMatch());
    }

    /**
     * 后续问题的一轮检索自修复：把确定性的独立问题兜底查询和一小段近期历史拼在一起
     * （即使模型判了证据不足也给第二次机会），并复用上一轮引用的分块作为锚点。
     */
    private SearchOutcome repairRetrieval(SearchOutcome current, String query, RepairContext repair, Actor actor) {
        try {
            String repairQuery = buildRepairQuery(query, repair.historyText(), props.getRetrieval().getMaxQueryLength());
            if (repairQuery == null || repairQuery.isBlank()) {
                return null;
            }
            SearchOutcome repaired = retrievalService.search(repair.kbId(), repairQuery, repair.filters(), repair.topK(),
                    actor, null, repair.anchorChunkIds());
            if (repaired == null || repaired.assembled() == null || repaired.assembled().isEmpty()) {
                return null;
            }
            return repaired;
        } catch (Exception e) {
            log.warn("retrieval repair failed, keeping initial retrieval: {}", e.getMessage());
            return null;
        }
    }

    static String buildRepairQuery(String query, String historyText, int maxLen) {
        if (query == null || query.isBlank()) {
            return query;
        }
        String fallback = QueryRewriter.buildStandaloneFallback(query, historyText);
        String base = fallback == null || fallback.isBlank() ? query : fallback;
        String compact = compactHistory(historyText);
        String combined = compact.isEmpty() ? base : (base + " " + compact).trim();
        if (combined.isBlank()) {
            combined = query;
        }
        int limit = Math.max(1, maxLen);
        return combined.length() > limit ? combined.substring(0, limit).trim() : combined;
    }

    private static String compactHistory(String historyText) {
        if (historyText == null || historyText.isBlank()) {
            return "";
        }
        String flat = historyText.replaceAll("\\s+", " ").trim();
        if (flat.length() <= MAX_REPAIR_QUERY_HISTORY_CHARS) {
            return flat;
        }
        return flat.substring(flat.length() - MAX_REPAIR_QUERY_HISTORY_CHARS).trim();
    }

    /**
     * 从流式 JSON 信封中提取顶层 "answer" 字符串字段的当前值（可能不完整）。
     * 块边界处没结束的转义序列留到下一个块再处理。
     */
    static String extractPartialAnswer(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        int key = raw.indexOf("\"answer\"");
        if (key < 0) {
            return null;
        }
        int colon = raw.indexOf(':', key + 8);
        if (colon < 0) {
            return null;
        }
        int i = colon + 1;
        while (i < raw.length() && Character.isWhitespace(raw.charAt(i))) {
            i++;
        }
        if (i >= raw.length() || raw.charAt(i) != '"') {
            return null;
        }
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < raw.length()) {
            char c = raw.charAt(i);
            if (c == '"') {
                break;
            }
            if (c == '\\') {
                if (i + 1 >= raw.length()) {
                    break;
                }
                char esc = raw.charAt(i + 1);
                switch (esc) {
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    case '/' -> sb.append('/');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (i + 5 >= raw.length()) {
                            return sb.toString();
                        }
                        String hex = raw.substring(i + 2, i + 6);
                        try {
                            sb.append((char) Integer.parseInt(hex, 16));
                        } catch (NumberFormatException e) {
                            return sb.toString();
                        }
                        i += 4;
                    }
                    default -> sb.append(esc);
                }
                i += 2;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    static String stripCitationMarkers(String text) {
        if (text == null) {
            return null;
        }
        return text.replaceAll("\\s*\\[\\d+]", "").replaceAll("[ \\t]{2,}", " ").trim();
    }

    private static List<String> extractAnchorChunkIds(ConversationService.ConversationContext ctx) {
        if (ctx == null || ctx.recentMessages() == null || ctx.recentMessages().isEmpty()) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        int assistantsWithCitations = 0;
        List<Map<String, Object>> messages = ctx.recentMessages();
        for (int i = messages.size() - 1; i >= 0; i--) {
            Map<String, Object> m = messages.get(i);
            if (m == null || !"assistant".equals(String.valueOf(m.get("role")))) {
                continue;
            }
            Object raw = m.get("citations");
            if (!(raw instanceof List<?> citations) || citations.isEmpty()) {
                continue;
            }
            assistantsWithCitations++;
            for (Object o : citations) {
                if (o instanceof Map<?, ?> cm && cm.get("chunkId") != null) {
                    String id = String.valueOf(cm.get("chunkId"));
                    if (!id.isBlank() && !ids.contains(id)) {
                        ids.add(id);
                    }
                }
            }
            if (assistantsWithCitations >= 2 || ids.size() >= 10) {
                break;
            }
        }
        return ids.size() > 10 ? new ArrayList<>(ids.subList(0, 10)) : ids;
    }

    private void sendError(SseEmitter emitter, AtomicBoolean cancelled, ErrorCode code, String message) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("code", code.name());
        err.put("message", message);
        send(emitter, "error", err, cancelled);
        emitter.complete();
    }

    private boolean send(SseEmitter emitter, String event, Object data, AtomicBoolean cancelled) {
        if (cancelled.get()) {
            return false;
        }
        try {
            emitter.send(SseEmitter.event().name(event).data(data));
            return true;
        } catch (IOException | IllegalStateException e) {
            cancelled.set(true);
            return false;
        }
    }

    private void dispose(AtomicReference<Disposable> ref) {
        Disposable d = ref.getAndSet(null);
        if (d != null && !d.isDisposed()) {
            d.dispose();
        }
    }

    private List<Citation> buildCitations(List<Integer> citationNos, List<ContextAssembler.AssembledItem> items,
                                          boolean insufficient) {
        List<Citation> out = new ArrayList<>();
        if (insufficient || citationNos == null) {
            return out;
        }
        for (Integer no : citationNos) {
            if (no == null || no < 1 || no > items.size()) {
                continue;
            }
            ContextAssembler.AssembledItem item = items.get(no - 1);
            out.add(new Citation(no, item.chunkId(), item.docId(), item.title(), item.pageNo(), item.sectionPath(), item.quote()));
        }
        return out;
    }

    private double cost(int promptTokens, int completionTokens) {
        KbProperties.ModelProps p = props.model("generation");
        return promptTokens / 1000.0 * p.getPriceInputPer1k() + completionTokens / 1000.0 * p.getPriceOutputPer1k();
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }
}
