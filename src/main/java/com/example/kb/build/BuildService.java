package com.example.kb.build;

import com.example.kb.chunk.Chunker;
import com.example.kb.chunk.ChunkParams;
import com.example.kb.chunk.ChunkStrategyRegistry;
import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.Ids;
import com.example.kb.common.KbException;
import com.example.kb.common.TraceContext;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.BuildStage;
import com.example.kb.domain.BuildStatus;
import com.example.kb.domain.BuildTask;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.DocumentRevision;
import com.example.kb.domain.DocumentType;
import com.example.kb.domain.Kb;
import com.example.kb.domain.Snapshot;
import com.example.kb.evaluation.BuildEvalGate;
import com.example.kb.graph.GraphBuilder;
import com.example.kb.index.SnapshotIndexer;
import com.example.kb.index.consistency.OutboxDispatcher;
import com.example.kb.index.consistency.OutboxService;
import com.example.kb.index.vector.VectorIndex;
import com.example.kb.ingest.ParseService;
import com.example.kb.ingest.UploadService;
import com.example.kb.ingest.storage.ObjectStorage;
import com.example.kb.observability.MetricsService;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.GraphRepository;
import com.example.kb.security.AclService;
import com.example.kb.security.AuditService;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * B-02/B-03/B-04/B-09/B-10 构建编排：PARSE -> CHUNK -> EMBED -> INDEX -> GRAPH -> EVAL，
 * 每个阶段都有检查点，可从最后一个完成的阶段续跑；未变更的 revision 增量复用；
 * 支持阶段重跑，active_revision_id 通过 CAS 推进。外部存储写入走 outbox 事件（H-11）。
 */
@Service
public class BuildService {

    private static final Logger log = LoggerFactory.getLogger(BuildService.class);

    private final KbProperties props;
    private final CatalogRepository catalog;
    private final ContentRepository content;
    private final BuildRepository builds;
    private final GraphRepository graphRepo;
    private final SnapshotIndexer snapshotIndexer;
    private final VectorIndex vectorIndex;
    private final OutboxService outboxService;
    private final OutboxDispatcher outboxDispatcher;
    private final Chunker chunker;
    private final ChunkStrategyRegistry strategyRegistry;
    private final ParseService parseService;
    private final EmbeddingModel embeddingModel;
    private final GraphBuilder graphBuilder;
    private final BuildEvalGate evalGate;
    private final AclService aclService;
    private final AuditService audit;
    private final ObjectStorage storage;
    private final BuildLockManager buildLock;
    private final MetricsService metrics;
    private final ExecutorService executor;
    private final UploadService uploadService;
    private final Set<String> cancelRequests = ConcurrentHashMap.newKeySet();

    public BuildService(KbProperties props, CatalogRepository catalog, ContentRepository content, BuildRepository builds,
                        GraphRepository graphRepo, SnapshotIndexer snapshotIndexer, VectorIndex vectorIndex,
                        OutboxService outboxService, OutboxDispatcher outboxDispatcher, Chunker chunker,
                        ChunkStrategyRegistry strategyRegistry, ParseService parseService, EmbeddingModel embeddingModel,
                        GraphBuilder graphBuilder, BuildEvalGate evalGate, AclService aclService, AuditService audit,
                        ObjectStorage storage, BuildLockManager buildLock, MetricsService metrics,
                        ExecutorService executor, UploadService uploadService) {
        this.props = props;
        this.catalog = catalog;
        this.content = content;
        this.builds = builds;
        this.graphRepo = graphRepo;
        this.snapshotIndexer = snapshotIndexer;
        this.vectorIndex = vectorIndex;
        this.outboxService = outboxService;
        this.outboxDispatcher = outboxDispatcher;
        this.chunker = chunker;
        this.strategyRegistry = strategyRegistry;
        this.parseService = parseService;
        this.embeddingModel = embeddingModel;
        this.graphBuilder = graphBuilder;
        this.evalGate = evalGate;
        this.aclService = aclService;
        this.audit = audit;
        this.storage = storage;
        this.buildLock = buildLock;
        this.metrics = metrics;
        this.executor = executor;
        this.uploadService = uploadService;
    }

    public String startBuild(String kbId, String mode, Actor actor) {
        aclService.requireWriteKb(kbId, actor);
        String normalizedMode = "FULL".equalsIgnoreCase(mode) ? "FULL" : "INCREMENTAL";
        String taskId = Ids.newId();
        acquireLock(kbId, taskId);
        Instant now = Instant.now();
        String snapshotId = Ids.newId();
        Map<String, Object> metricsMap = new LinkedHashMap<>();
        metricsMap.put("mode", normalizedMode);
        metricsMap.put("docRevisions", Map.of());
        Snapshot snapshot = new Snapshot(snapshotId, kbId, taskId, "BUILDING", 0, 0, metricsMap, now, now);
        builds.insertSnapshot(snapshot);
        Map<String, Object> checkpoint = new LinkedHashMap<>();
        checkpoint.put("mode", normalizedMode);
        checkpoint.put("completed", List.of());
        checkpoint.put("docRevisions", Map.of());
        checkpoint.put("stageData", Map.of());
        BuildTask task = new BuildTask(taskId, kbId, snapshotId, normalizedMode, "PENDING", "PARSE", checkpoint, null, null,
                actor.userId(), now, now);
        builds.insertTask(task);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("buildTaskId", taskId);
        detail.put("snapshotId", snapshotId);
        detail.put("mode", normalizedMode);
        audit.success(null, "BUILD", detail);
        try {
            submit(taskId, actor);
        } catch (RuntimeException e) {
            cleanupFailedSubmission(taskId, snapshotId, "PARSE", e.getMessage());
            if (buildLock.isHeldBy(kbId, taskId)) {
                buildLock.release(kbId, taskId);
            }
            throw e;
        }
        return taskId;
    }

    private void cleanupFailedSubmission(String taskId, String snapshotId, String stage, String message) {
        Instant now = Instant.now();
        BuildTask current = builds.findTask(taskId).orElse(null);
        if (current != null && ("PENDING".equals(current.status()) || "RUNNING".equals(current.status()))) {
            Map<String, Object> checkpoint = new LinkedHashMap<>(current.checkpoint() == null ? Map.of() : current.checkpoint());
            checkpoint.put("lastFailedStage", stage);
            builds.updateTaskState(taskId, "FAILED", stage, checkpoint, ErrorCode.BUILD_STAGE_FAILED.name(),
                    message == null ? "构建任务提交失败" : message, now);
        }
        Snapshot snap = builds.findSnapshot(snapshotId).orElse(null);
        if (snap != null && "BUILDING".equals(snap.status())) {
            builds.updateSnapshotStatus(snap.id(), "FAILED", now);
        }
    }

    /** 启动恢复：进程崩溃时遗留的 PENDING/RUNNING 任务标记为 FAILED，之后可以接着跑完。 */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterruptedBuilds() {
        int recovered = 0;
        for (BuildTask task : builds.listUnfinishedTasks()) {
            if (!"PENDING".equals(task.status()) && !"RUNNING".equals(task.status())) {
                continue;
            }
            Instant now = Instant.now();
            Map<String, Object> checkpoint = new LinkedHashMap<>(task.checkpoint() == null ? Map.of() : task.checkpoint());
            checkpoint.put("lastFailedStage", task.stage());
            checkpoint.put("interrupted", true);
            builds.updateTaskState(task.id(), "FAILED", task.stage(), checkpoint, ErrorCode.BUILD_STAGE_FAILED.name(),
                    "构建进程中断，任务已标记失败，可重试或恢复", now);
            Snapshot snap = builds.findSnapshot(task.snapshotId()).orElse(null);
            if (snap != null && "BUILDING".equals(snap.status())) {
                builds.updateSnapshotStatus(snap.id(), "FAILED", now);
            }
            if (buildLock.isHeldBy(task.kbId(), task.id())) {
                buildLock.release(task.kbId(), task.id());
            }
            recovered++;
        }
        if (recovered > 0) {
            log.warn("recovered {} interrupted build task(s)", recovered);
        }
    }

    private void acquireLock(String kbId, String taskId) {
        if (buildLock.tryAcquire(kbId, taskId)) {
            return;
        }
        if ("queue".equalsIgnoreCase(props.getBuild().getOnConcurrency())) {
            long deadline = System.currentTimeMillis() + props.getBuild().getLockWaitSeconds() * 1000L;
            while (System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new KbException(ErrorCode.BUILD_LOCKED);
                }
                if (buildLock.tryAcquire(kbId, taskId)) {
                    return;
                }
            }
        }
        throw new KbException(ErrorCode.BUILD_LOCKED);
    }

    private void submit(String taskId, Actor actor) {
        if (!props.getBuild().isAsync()) {
            runBuild(taskId);
            return;
        }
        executor.submit(() -> {
            try {
                runBuild(taskId);
            } catch (Exception e) {
                log.warn("build task failed taskId={} error={}", taskId, e.getMessage());
            }
        });
    }

    private void requireTaskTransition(String from, String to) {
        if (from == null || to == null || from.equals(to)) {
            return;
        }
        StateMachines.require(BuildStatus.valueOf(from), BuildStatus.valueOf(to));
    }

    private void updateTaskChecked(String taskId, String from, String to, String stage, Map<String, Object> checkpoint,
                                   String errorCode, String errorMessage, Instant now) {
        requireTaskTransition(from, to);
        builds.updateTaskState(taskId, to, stage, checkpoint, errorCode, errorMessage, now);
    }

    private void acquireLockIfNeeded(String kbId, String taskId) {
        if (buildLock.isHeldBy(kbId, taskId)) {
            return;
        }
        if (buildLock.isHeld(kbId)) {
            throw new KbException(ErrorCode.BUILD_LOCKED);
        }
        acquireLock(kbId, taskId);
    }

    /** B-01：取消 PENDING 或 RUNNING 状态的构建；执行中的 worker 在下一个阶段边界停下。 */
    public BuildTask cancel(String taskId, Actor actor) {
        BuildTask task = builds.findTask(taskId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "构建任务不存在"));
        aclService.requireWriteKb(task.kbId(), actor);
        if ("SUCCEEDED".equals(task.status()) || "FAILED".equals(task.status()) || "CANCELLED".equals(task.status())) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "当前任务状态不允许取消: " + task.status());
        }
        cancelRequests.add(taskId);
        Map<String, Object> checkpoint = new LinkedHashMap<>(task.checkpoint() == null ? Map.of() : task.checkpoint());
        checkpoint.put("cancelled", true);
        checkpoint.put("cancelRequestedAt", Instant.now().toString());
        Instant now = Instant.now();
        builds.updateTaskState(taskId, "CANCELLED", task.stage(), checkpoint, "BUILD_CANCELLED", "构建任务已取消", now);
        Snapshot snap = builds.findSnapshot(task.snapshotId()).orElse(null);
        if (snap != null && "BUILDING".equals(snap.status())) {
            Map<String, Object> metrics = new LinkedHashMap<>(snap.metrics() == null ? Map.of() : snap.metrics());
            metrics.put("cancelled", true);
            builds.updateSnapshotCounts(snap.id(), snap.chunkCount(), snap.docCount(), metrics, now);
            builds.updateSnapshotStatus(snap.id(), "FAILED", now);
        }
        // 锁的释放归 worker 任务（或启动恢复）管；取消时绝不能释放同一知识库下其他任务的锁。
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("buildTaskId", taskId);
        detail.put("kbId", task.kbId());
        detail.put("status", "CANCELLED");
        audit.success(null, "BUILD_CANCEL", detail);
        return builds.findTask(taskId).orElse(task);
    }

    private boolean isCancelRequested(String taskId) {
        if (cancelRequests.contains(taskId)) {
            return true;
        }
        return builds.findTask(taskId).map(t -> "CANCELLED".equals(t.status())).orElse(false);
    }

    private void finalizeCancelled(String taskId, BuildTask task, Map<String, Object> checkpoint, String stage) {
        Instant now = Instant.now();
        checkpoint.put("cancelled", true);
        BuildTask current = builds.findTask(taskId).orElse(task);
        if (!"CANCELLED".equals(current.status())) {
            updateTaskChecked(taskId, current.status(), "CANCELLED", stage, checkpoint, "BUILD_CANCELLED", "构建任务已取消", now);
        } else {
            builds.updateTaskState(taskId, "CANCELLED", stage, checkpoint, "BUILD_CANCELLED", "构建任务已取消", now);
        }
        Snapshot snap = builds.findSnapshot(task.snapshotId()).orElse(null);
        if (snap != null && "BUILDING".equals(snap.status())) {
            Map<String, Object> metrics = new LinkedHashMap<>(snap.metrics() == null ? Map.of() : snap.metrics());
            metrics.put("cancelled", true);
            builds.updateSnapshotCounts(snap.id(), snap.chunkCount(), snap.docCount(), metrics, now);
            builds.updateSnapshotStatus(snap.id(), "FAILED", now);
        }
        cancelRequests.remove(taskId);
    }

    public BuildTask resume(String taskId, Actor actor) {
        BuildTask task = builds.findTask(taskId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "构建任务不存在"));
        aclService.requireWriteKb(task.kbId(), actor);
        if ("SUCCEEDED".equals(task.status())) {
            return task;
        }
        if ("CANCELLED".equals(task.status())) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "已取消的任务不可恢复");
        }
        if ("RUNNING".equals(task.status())) {
            throw new KbException(ErrorCode.BUILD_LOCKED);
        }
        acquireLockIfNeeded(task.kbId(), taskId);
        try {
            submit(taskId, actor);
        } catch (RuntimeException e) {
            cleanupFailedSubmission(taskId, task.snapshotId(), task.stage(), e.getMessage());
            if (buildLock.isHeldBy(task.kbId(), taskId)) {
                buildLock.release(task.kbId(), taskId);
            }
            throw e;
        }
        return builds.findTask(taskId).orElse(task);
    }

    public String rerunStage(String taskId, String stageValue, Actor actor) {
        BuildStage stage = BuildStage.parse(stageValue);
        if (stage == null) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "未知构建阶段: " + stageValue);
        }
        BuildTask task = builds.findTask(taskId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "构建任务不存在"));
        aclService.requireWriteKb(task.kbId(), actor);
        if ("RUNNING".equals(task.status())) {
            throw new KbException(ErrorCode.BUILD_LOCKED);
        }
        if ("SUCCEEDED".equals(task.status()) || "CANCELLED".equals(task.status())) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "当前任务状态不允许重跑阶段，请发起新的构建");
        }
        Snapshot snapshot = builds.findSnapshot(task.snapshotId()).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "快照不存在"));
        if ("PUBLISHED".equals(snapshot.status()) || "PURGED".equals(snapshot.status())) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "已发布或已清理快照不可原地重跑，请发起新的构建");
        }
        acquireLockIfNeeded(task.kbId(), taskId);
        Map<String, Object> checkpoint = new LinkedHashMap<>(task.checkpoint());
        List<String> completed = new ArrayList<>(stringList(checkpoint.get("completed")));
        completed.removeIf(s -> {
            BuildStage bs = BuildStage.parse(s);
            return bs != null && bs.ordinal() >= stage.ordinal();
        });
        checkpoint.put("completed", completed);
        Map<String, String> docRevisions = new LinkedHashMap<>();
        Object raw = checkpoint.get("docRevisions");
        if (raw instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                docRevisions.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            }
        }
        prepareRerun(stage, docRevisions, task.kbId(), task.snapshotId());
        Instant now = Instant.now();
        builds.updateTaskState(taskId, task.status(), stage.name(), checkpoint, null, null, now);
        try {
            submit(taskId, actor);
        } catch (RuntimeException e) {
            cleanupFailedSubmission(taskId, task.snapshotId(), stage.name(), e.getMessage());
            if (buildLock.isHeldBy(task.kbId(), taskId)) {
                buildLock.release(task.kbId(), taskId);
            }
            throw e;
        }
        return taskId;
    }

    private void prepareRerun(BuildStage stage, Map<String, String> docRevisions, String kbId, String snapshotId) {
        Instant now = Instant.now();
        for (String revId : docRevisions.values()) {
            switch (stage) {
                case PARSE -> catalog.resetRevisionForReparse(revId, now);
                case CHUNK -> catalog.updateRevisionStatus(revId, "PARSED", now);
                case EMBED -> content.clearEmbeddingsByRevision(revId);
                case GRAPH -> graphRepo.deleteRelationsBySnapshot(kbId, snapshotId);
                default -> {
                    // INDEX / EVAL 基于已有产物重建
                }
            }
        }
    }

    public void runBuild(String taskId) {
        BuildTask task = builds.findTask(taskId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "构建任务不存在"));
        if ("SUCCEEDED".equals(task.status()) || "CANCELLED".equals(task.status())) {
            if (buildLock.isHeldBy(task.kbId(), taskId)) {
                buildLock.release(task.kbId(), taskId);
            }
            return;
        }
        acquireLockIfNeeded(task.kbId(), taskId);
        String previousTrace = TraceContext.traceId();
        TraceContext.setTraceId(taskId);
        Map<String, Object> checkpoint = new LinkedHashMap<>(task.checkpoint());
        List<String> completed = new ArrayList<>(stringList(checkpoint.get("completed")));
        Map<String, Object> stageData = new LinkedHashMap<>(asMap(checkpoint.get("stageData")));
        Map<String, String> docRevisions = new LinkedHashMap<>();
        if (checkpoint.get("docRevisions") instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                docRevisions.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            }
        }
        checkpoint.put("completed", completed);
        checkpoint.put("stageData", stageData);
        checkpoint.put("docRevisions", new LinkedHashMap<>(docRevisions));
        String mode = task.mode() == null ? "INCREMENTAL" : task.mode();
        checkpoint.put("mode", mode);
        String currentStage = task.stage() == null ? "PARSE" : task.stage();
        try {
            if (isCancelRequested(taskId)) {
                finalizeCancelled(taskId, task, checkpoint, currentStage);
                return;
            }
            updateTaskChecked(taskId, task.status(), "RUNNING", currentStage, checkpoint, null, null, Instant.now());
            for (BuildStage stage : BuildStage.values()) {
                if (completed.contains(stage.name())) {
                    continue;
                }
                if (isCancelRequested(taskId)) {
                    finalizeCancelled(taskId, task, checkpoint, currentStage);
                    return;
                }
                currentStage = stage.name();
                builds.updateTaskState(taskId, "RUNNING", currentStage, checkpoint, null, null, Instant.now());
                long start = System.nanoTime();
                switch (stage) {
                    case PARSE -> parseStage(task.kbId(), checkpoint, docRevisions, stageData);
                    case CHUNK -> chunkStage(task.kbId(), task.snapshotId(), mode, docRevisions, stageData);
                    case EMBED -> embedStage(docRevisions, stageData);
                    case INDEX -> indexStage(task.kbId(), task.snapshotId(), docRevisions, stageData);
                    case GRAPH -> graphStage(task.kbId(), task.snapshotId(), docRevisions, stageData);
                    case EVAL -> evalStage(task.kbId(), task.snapshotId(), stageData);
                }
                metrics.recordStage("build_" + stage.name().toLowerCase(), java.time.Duration.ofNanos(System.nanoTime() - start));
                completed.add(stage.name());
                checkpoint.put("completed", new ArrayList<>(completed));
                checkpoint.put("docRevisions", new LinkedHashMap<>(docRevisions));
                checkpoint.put("stageData", stageData);
                checkpoint.put("lastCompletedStage", stage.name());
                if (isCancelRequested(taskId)) {
                    finalizeCancelled(taskId, task, checkpoint, stage.name());
                    return;
                }
                builds.updateTaskState(taskId, "RUNNING", stage.name(), checkpoint, null, null, Instant.now());
            }
            if (isCancelRequested(taskId)) {
                finalizeCancelled(taskId, task, checkpoint, "EVAL");
                return;
            }
            updateTaskChecked(taskId, "RUNNING", "SUCCEEDED", "EVAL", checkpoint, null, null, Instant.now());
            cancelRequests.remove(taskId);
        } catch (Exception e) {
            if (isCancelRequested(taskId)) {
                finalizeCancelled(taskId, task, checkpoint, currentStage);
                return;
            }
            KbException ke = e instanceof KbException k ? k : new KbException(ErrorCode.BUILD_STAGE_FAILED,
                    currentStage + ": " + e.getMessage(), e);
            checkpoint.put("lastFailedStage", currentStage);
            checkpoint.put("completed", new ArrayList<>(completed));
            checkpoint.put("stageData", stageData);
            checkpoint.put("docRevisions", new LinkedHashMap<>(docRevisions));
            BuildTask latest = builds.findTask(taskId).orElse(task);
            updateTaskChecked(taskId, latest.status(), "FAILED", currentStage, checkpoint, ke.code().name(), ke.getMessage(), Instant.now());
            Snapshot snap = builds.findSnapshot(task.snapshotId()).orElse(null);
            if (snap != null && "BUILDING".equals(snap.status())) {
                builds.updateSnapshotStatus(snap.id(), "FAILED", Instant.now());
            }
            if (!props.getBuild().isAsync()) {
                throw ke;
            }
            log.warn("build task {} failed at stage {}: {}", taskId, currentStage, ke.getMessage());
        } finally {
            if (buildLock.isHeldBy(task.kbId(), taskId)) {
                buildLock.release(task.kbId(), taskId);
            }
            TraceContext.setTraceId(previousTrace);
        }
    }

    private void parseStage(String kbId, Map<String, Object> checkpoint, Map<String, String> docRevisions, Map<String, Object> stageData) {
        List<DocumentRecord> docs = catalog.listDocumentsByKb(kbId, false);
        Map<String, String> targets = new LinkedHashMap<>();
        int skipped = 0;
        int reparsed = 0;
        for (DocumentRecord doc : docs) {
            DocumentRevision latest = catalog.latestRevision(doc.id()).orElse(null);
            if (latest == null) {
                skipped++;
                continue;
            }
            DocumentRevision target = latest;
            if ("FAILED".equals(latest.status()) || latest.parsed() == null) {
                target = doc.activeRevisionId() == null ? null : catalog.findRevision(doc.activeRevisionId()).orElse(null);
            }
            if (target == null) {
                skipped++;
                continue;
            }
            if ("DRAFT".equals(target.status()) || target.parsed() == null) {
                byte[] bytes;
                try {
                    bytes = storage.get(doc.sourceUri());
                } catch (IOException e) {
                    throw new KbException(ErrorCode.STORAGE_UNAVAILABLE, "读取原始文件失败: " + e.getMessage(), e);
                }
                if (bytes == null) {
                    skipped++;
                    continue;
                }
                DocumentType type = DocumentType.fromName(doc.fileType());
                if (type == null) {
                    type = DocumentType.fromExtension(doc.sourceName());
                }
                if (type == null) {
                    skipped++;
                    continue;
                }
                ParseService.ParseOutcome outcome = parseService.parse(doc, target, bytes, doc.sourceName(), type);
                reparsed++;
                if ("FAILED".equals(outcome.parseStatus())) {
                    if (doc.activeRevisionId() != null) {
                        DocumentRevision active = catalog.findRevision(doc.activeRevisionId()).orElse(null);
                        if (active != null && active.parsed() != null) {
                            targets.put(doc.id(), active.id());
                        } else {
                            skipped++;
                        }
                    } else {
                        skipped++;
                    }
                    continue;
                }
                target = catalog.findRevision(target.id()).orElse(target);
            }
            targets.put(doc.id(), target.id());
        }
        docRevisions.clear();
        docRevisions.putAll(targets);
        checkpoint.put("docRevisions", new LinkedHashMap<>(docRevisions));
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("documents", targets.size());
        info.put("skipped", skipped);
        info.put("reparsed", reparsed);
        stageData.put("parse", info);
    }

    private void chunkStage(String kbId, String snapshotId, String mode, Map<String, String> docRevisions,
                            Map<String, Object> stageData) {
        Kb kb = catalog.findKb(kbId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "知识空间不存在"));
        int totalChunks = 0;
        int rechunked = 0;
        int reused = 0;
        Map<String, String> degraded = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : docRevisions.entrySet()) {
            DocumentRecord doc = catalog.findDocument(e.getKey(), false).orElse(null);
            DocumentRevision rev = catalog.findRevision(e.getValue()).orElse(null);
            if (doc == null || rev == null || rev.parsed() == null) {
                continue;
            }
            boolean reuse = "INCREMENTAL".equals(mode) && "BUILT".equals(rev.status())
                    && content.countChunksByRevision(rev.id()) > 0;
            if (!reuse) {
                ChunkParams params = resolveParams(kb, doc, rev);
                Chunker.ChunkResult result = chunker.chunkAndPersist(doc, rev, kb, params);
                if (result.degradeAction() != null) {
                    degraded.put(doc.id(), result.degradeAction());
                }
                rechunked++;
            } else {
                reused++;
            }
            totalChunks += (int) content.countChunksByRevision(rev.id());
        }
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElseThrow();
        Map<String, Object> snapshotMetrics = new LinkedHashMap<>(snapshot.metrics() == null ? Map.of() : snapshot.metrics());
        snapshotMetrics.put("docRevisions", new LinkedHashMap<>(docRevisions));
        builds.updateSnapshotCounts(snapshotId, totalChunks, docRevisions.size(), snapshotMetrics, Instant.now());
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("chunks", totalChunks);
        info.put("rechunkedDocuments", rechunked);
        info.put("reusedDocuments", reused);
        info.put("degradedDocuments", degraded);
        stageData.put("chunk", info);
    }

    private ChunkParams resolveParams(Kb kb, DocumentRecord doc, DocumentRevision rev) {
        ChunkParams base = ChunkParams.from(props.getChunk(), null, kb.chunkConfig());
        DocumentType type = DocumentType.fromName(doc.fileType());
        if (type == null) {
            type = DocumentType.fromExtension(doc.sourceName());
        }
        String strategy = strategyRegistry.resolve(type == null ? DocumentType.TEXT : type, kb.defaultStrategy(),
                kb.chunkConfig(), rev.parsed(), base.parentChildEnabled());
        return new ChunkParams(strategy, base.windowTokens(), base.overlapRatio(), base.maxTokens(),
                base.parentChildEnabled(), base.semanticThreshold(), base.minChars());
    }

    private void embedStage(Map<String, String> docRevisions, Map<String, Object> stageData) {
        KbProperties.ModelProps emb = props.model("embedding");
        String version = emb.versionTag();
        String modelName = emb.effectiveName();
        int embedded = 0;
        int batches = 0;
        int batchSize = Math.max(1, emb.getBatchSize());
        int dimensions = Math.max(1, emb.getDimensions());
        for (String revId : docRevisions.values()) {
            List<Chunk> missing = content.findChunksMissingEmbedding(revId, version, dimensions);
            for (int from = 0; from < missing.size(); from += batchSize) {
                List<Chunk> batch = missing.subList(from, Math.min(missing.size(), from + batchSize));
                List<String> texts = batch.stream().map(Chunk::content).toList();
                List<float[]> vectors = embeddingModel.embed(texts);
                batches++;
                for (int i = 0; i < batch.size(); i++) {
                    content.updateChunkEmbedding(batch.get(i).id(), vectors.get(i), modelName, version);
                    embedded++;
                }
            }
        }
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("embedded", embedded);
        info.put("batches", batches);
        info.put("version", version);
        info.put("dimensions", dimensions);
        stageData.put("embed", info);
    }

    private void indexStage(String kbId, String snapshotId, Map<String, String> docRevisions, Map<String, Object> stageData) {
        String eventId = outboxService.enqueue(kbId + ":" + snapshotId, "INDEX_BUILD",
                Map.of("kbId", kbId, "snapshotId", snapshotId));
        outboxDispatcher.dispatchEvent(eventId);
        if (!vectorIndex.indexExists(kbId, snapshotId)) {
            throw new KbException(ErrorCode.BUILD_STAGE_FAILED, "向量索引构建失败");
        }
        Instant now = Instant.now();
        // H-05：active_revision_id 和文档索引信息只在快照发布时切换（DeploymentService）；
        // 灰度快照或被评测拒绝的快照不会暴露未审批的内容。
        for (String revId : docRevisions.values()) {
            DocumentRevision rev = catalog.findRevision(revId).orElse(null);
            if (rev == null || "BUILT".equals(rev.status())) {
                continue;
            }
            catalog.updateRevisionStatus(revId, "BUILT", now);
        }
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElseThrow();
        Map<String, Object> snapshotMetrics = new LinkedHashMap<>(snapshot.metrics() == null ? Map.of() : snapshot.metrics());
        snapshotMetrics.put("indexBuilt", true);
        snapshotMetrics.put("indexedAt", now.toString());
        builds.updateSnapshotCounts(snapshotId, snapshot.chunkCount(), snapshot.docCount(), snapshotMetrics, now);
        stageData.put("index", Map.of("snapshotId", snapshotId, "documents", docRevisions.size()));
    }

    private void graphStage(String kbId, String snapshotId, Map<String, String> docRevisions, Map<String, Object> stageData) {
        List<Chunk> chunks = new ArrayList<>();
        for (String revId : docRevisions.values()) {
            List<Chunk> revChunks = content.findChunksByRevision(revId);
            Set<String> parentIds = new HashSet<>();
            for (Chunk c : revChunks) {
                if (c.parentChunkId() != null) {
                    parentIds.add(c.parentChunkId());
                }
            }
            for (Chunk c : revChunks) {
                if (!parentIds.contains(c.id())) {
                    chunks.add(c);
                }
            }
        }
        GraphBuilder.GraphBuildResult result = graphBuilder.buildForSnapshot(kbId, snapshotId, chunks);
        int mirrored = 0;
        for (String eventId : result.eventIds()) {
            if (outboxDispatcher.dispatchEvent(eventId)) {
                mirrored++;
            }
        }
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("entities", result.entityCount());
        info.put("relations", result.relationCount());
        info.put("pendingRelations", result.pendingRelations());
        info.put("reviewTasks", result.reviewTasks());
        info.put("mirroredEvents", mirrored);
        stageData.put("graph", info);
    }

    private void evalStage(String kbId, String snapshotId, Map<String, Object> stageData) {
        String gitCommit = System.getenv().getOrDefault("GIT_COMMIT",
                System.getenv().getOrDefault("KB_GIT_COMMIT",
                        System.getProperty("GIT_COMMIT",
                                System.getProperty("KB_GIT_COMMIT", "unknown"))));
        BuildEvalGate.Result result = evalGate.evaluateForGate(kbId, snapshotId, props.getEval().getDefaultSetVersion(), gitCommit);
        Instant now = Instant.now();
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElseThrow();
        Map<String, Object> snapshotMetrics = new LinkedHashMap<>(snapshot.metrics() == null ? Map.of() : snapshot.metrics());
        snapshotMetrics.put("eval", result.metrics());
        snapshotMetrics.put("evalPassed", result.passed());
        builds.updateSnapshotCounts(snapshotId, snapshot.chunkCount(), snapshot.docCount(), snapshotMetrics, now);
        builds.updateSnapshotStatus(snapshotId, result.passed() ? "VALIDATED" : "REJECTED", now);
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("passed", result.passed());
        info.put("reason", result.reason());
        info.put("metrics", result.metrics());
        stageData.put("eval", info);
    }

    /** B-09 单文档重建：生成新的 revision，并触发知识库增量构建。 */
    public String rebuildDocument(String docId, Actor actor) {
        DocumentRecord doc = aclService.requireWriteDocument(docId, actor);
        byte[] bytes;
        try {
            bytes = storage.get(doc.sourceUri());
        } catch (IOException e) {
            throw new KbException(ErrorCode.STORAGE_UNAVAILABLE, "读取原始文件失败", e);
        }
        if (bytes == null) {
            throw new KbException(ErrorCode.STORAGE_UNAVAILABLE, "原始文件不存在，无法重建");
        }
        uploadService.uploadNewVersion(docId, doc.sourceName() == null ? doc.id() + ".txt" : doc.sourceName(), bytes, actor);
        return startBuild(doc.kbId(), "INCREMENTAL", actor);
    }

    public BuildTask getTask(String taskId) {
        return builds.findTask(taskId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "构建任务不存在"));
    }

    public com.example.kb.common.PageResult<BuildTask> listTasks(String kbId, String status, com.example.kb.common.PageQuery page) {
        List<BuildTask> items = builds.listTasks(kbId, status, page.size(), page.offset());
        return com.example.kb.common.PageResult.of(items, page, builds.countTasks(kbId, status));
    }

    @SuppressWarnings("unchecked")
    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            List<String> out = new ArrayList<>();
            for (Object o : list) {
                out.add(String.valueOf(o));
            }
            return out;
        }
        return new ArrayList<>();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                out.put(String.valueOf(e.getKey()), e.getValue());
            }
            return out;
        }
        return new LinkedHashMap<>();
    }
}
