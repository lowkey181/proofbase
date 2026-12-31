package com.example.kb.release;

import com.example.kb.build.StateMachines;
import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.Hashing;
import com.example.kb.common.KbException;
import com.example.kb.common.PageQuery;
import com.example.kb.common.PageResult;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.Deployment;
import com.example.kb.domain.DeploymentStatus;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.Snapshot;
import com.example.kb.domain.SnapshotStatus;
import com.example.kb.index.consistency.OutboxDispatcher;
import com.example.kb.index.consistency.OutboxService;
import com.example.kb.index.lexical.EsLexicalIndex;
import com.example.kb.index.vector.PgVectorIndex;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.ReleaseRepository;
import com.example.kb.retrieval.QueryCache;
import com.example.kb.security.AclService;
import com.example.kb.security.AuditService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * B-06/B-07/B-08 发布管理：发布（直接或灰度）、回滚（新 ACTIVE 记录指向历史快照）、
 * 灰度暂停/恢复、别名切换和缓存失效。非法状态迁移抛 BUILD_STATE_INVALID（409）；
 * 发布被评测拒绝的快照抛 EVAL_GATE_FAILED（422）。
 */
@Service
public class DeploymentService {

    private static final Logger log = LoggerFactory.getLogger(DeploymentService.class);

    private final ReleaseRepository release;
    private final BuildRepository builds;
    private final OutboxService outboxService;
    private final OutboxDispatcher outboxDispatcher;
    private final QueryCache cache;
    private final AclService aclService;
    private final AuditService audit;
    private final KbProperties props;
    private final com.example.kb.repository.QueryRepository queryRepo;
    private final com.example.kb.repository.CatalogRepository catalog;
    private final com.example.kb.index.SnapshotIndexer snapshotIndexer;

    public DeploymentService(ReleaseRepository release, BuildRepository builds, OutboxService outboxService,
                             OutboxDispatcher outboxDispatcher, QueryCache cache, AclService aclService,
                             AuditService audit, KbProperties props,
                             com.example.kb.repository.QueryRepository queryRepo,
                             com.example.kb.repository.CatalogRepository catalog,
                             com.example.kb.index.SnapshotIndexer snapshotIndexer) {
        this.release = release;
        this.builds = builds;
        this.outboxService = outboxService;
        this.outboxDispatcher = outboxDispatcher;
        this.cache = cache;
        this.aclService = aclService;
        this.audit = audit;
        this.props = props;
        this.queryRepo = queryRepo;
        this.catalog = catalog;
        this.snapshotIndexer = snapshotIndexer;
    }

    public record Routing(Deployment active, Deployment graying, String primarySnapshotId, String shadowSnapshotId,
                          boolean dualRun, boolean grayHit) {
    }

    @Transactional
    public Deployment publish(String kbId, String snapshotId, Integer grayRatio, Boolean dualRun, Actor actor) {
        aclService.requireWriteKb(kbId, actor);
        Snapshot snapshot = builds.findSnapshot(snapshotId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "快照不存在"));
        if (!snapshot.kbId().equals(kbId)) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "快照不属于该知识空间");
        }
        SnapshotStatus snapStatus = SnapshotStatus.valueOf(snapshot.status());
        if (snapStatus == SnapshotStatus.REJECTED) {
            throw new KbException(ErrorCode.EVAL_GATE_FAILED);
        }
        if (snapStatus == SnapshotStatus.BUILDING || snapStatus == SnapshotStatus.FAILED) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "快照尚未完成构建或构建失败，不可发布");
        }
        if (snapStatus == SnapshotStatus.PURGED) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "已清理的快照不可发布");
        }
        if (snapStatus == SnapshotStatus.PUBLISHED) {
            Optional<Deployment> activeNow = release.currentActive(kbId);
            if (activeNow.isPresent() && activeNow.get().snapshotId().equals(snapshotId)) {
                throw new KbException(ErrorCode.BUILD_STATE_INVALID, "该快照已是当前生效版本");
            }
        }
        requireEvalPassed(snapshot);
        requireIndexBuilt(kbId, snapshotId);
        Optional<Deployment> grayingNow = release.currentGraying(kbId);
        if (grayingNow.isPresent()) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "存在进行中的灰度发布，请先完成或回滚");
        }
        Instant now = Instant.now();
        int version = release.nextVersion(kbId);
        boolean gray = (grayRatio != null && grayRatio > 0 && grayRatio < 100) || Boolean.TRUE.equals(dualRun);
        Deployment deployment;
        if (gray) {
            int ratio = grayRatio == null ? 10 : Math.max(1, Math.min(99, grayRatio));
            deployment = new Deployment(com.example.kb.common.Ids.newId(), kbId, snapshotId, version, DeploymentStatus.GRAYING.name(),
                    ratio, Boolean.TRUE.equals(dualRun), actor.userId(), null, null, null, null, now);
            release.insertDeployment(deployment);
        } else {
            Optional<Deployment> old = release.currentActive(kbId);
            old.ifPresent(o -> {
                StateMachines.require(DeploymentStatus.valueOf(o.status()), DeploymentStatus.SUPERSEDED);
                release.markSuperseded(o.id());
                if (!o.snapshotId().equals(snapshotId)) {
                    builds.findSnapshot(o.snapshotId()).ifPresent(oldSnap ->
                            transitionSnapshot(oldSnap, SnapshotStatus.ROLLED_BACK, now));
                }
            });
            transitionSnapshot(snapshot, SnapshotStatus.PUBLISHED, now);
            deployment = new Deployment(com.example.kb.common.Ids.newId(), kbId, snapshotId, version, DeploymentStatus.ACTIVE.name(),
                    100, false, actor.userId(), null, null, now, null, now);
            release.insertDeployment(deployment);
            activateSnapshotRevisions(snapshot, now);
            switchAlias(kbId, snapshotId);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("deploymentId", deployment.id());
        detail.put("snapshotId", snapshotId);
        detail.put("status", deployment.status());
        detail.put("grayRatio", deployment.grayRatio());
        detail.put("dualRun", deployment.dualRun());
        audit.success(null, "PUBLISH", detail);
        return deployment;
    }

    private void requireEvalPassed(Snapshot snapshot) {
        Map<String, Object> metrics = snapshot.metrics();
        if (metrics == null || !Boolean.TRUE.equals(metrics.get("evalPassed"))) {
            throw new KbException(ErrorCode.EVAL_GATE_FAILED);
        }
    }

    private void requireIndexBuilt(String kbId, String snapshotId) {
        Map<String, Object> info = snapshotIndexer.snapshotInfo(kbId, snapshotId);
        if (!Boolean.TRUE.equals(info.get("vectorExists"))) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "快照向量索引不存在，请先重建索引");
        }
        Integer dims = snapshotIndexer.snapshotVectorDimensions(kbId, snapshotId);
        int configured = props.model("embedding").getDimensions();
        if (dims != null && configured > 0 && dims != configured) {
            throw new KbException(ErrorCode.INDEX_MODEL_MISMATCH, "快照向量维度与当前 embedding 配置不一致: index=" + dims
                    + " configured=" + configured + "，请使用当前配置重新构建快照");
        }
    }

    private void transitionSnapshot(Snapshot snapshot, SnapshotStatus target, Instant now) {
        SnapshotStatus current = SnapshotStatus.valueOf(snapshot.status());
        if (current == target) {
            return;
        }
        StateMachines.require(current, target);
        builds.updateSnapshotStatus(snapshot.id(), target.name(), now);
    }

    /** B-04/H-05：发布/转正/回滚时原子地激活快照的目标 revision。 */
    private void activateSnapshotRevisions(Snapshot snapshot, Instant now) {
        for (Map.Entry<String, String> e : snapshotIndexer.targetRevisions(snapshot).entrySet()) {
            DocumentRecord doc = catalog.findDocument(e.getKey(), false).orElse(null);
            if (doc == null) {
                continue;
            }
            String targetRev = e.getValue();
            if (!targetRev.equals(doc.activeRevisionId())) {
                boolean switched = catalog.compareAndSetActiveRevision(doc.id(), doc.activeRevisionId(), targetRev, now);
                if (!switched) {
                    throw new KbException(ErrorCode.BUILD_STATE_INVALID, "活动版本 CAS 推进失败: " + doc.id());
                }
            }
            catalog.updateDocumentIndexInfo(doc.id(), targetRev, snapshot.id(), now);
        }
    }

    @Transactional
    public Deployment rollback(String deploymentId, String targetSnapshotId, Actor actor) {
        Deployment dep = release.findDeployment(deploymentId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "发布记录不存在"));
        aclService.requireWriteKb(dep.kbId(), actor);
        DeploymentStatus currentStatus = DeploymentStatus.valueOf(dep.status());
        if (currentStatus == DeploymentStatus.SUPERSEDED || currentStatus == DeploymentStatus.ROLLED_BACK) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "当前发布记录不可回滚");
        }
        StateMachines.require(currentStatus, DeploymentStatus.ROLLED_BACK);
        Optional<Deployment> activeOpt = release.currentActive(dep.kbId());
        String targetId = targetSnapshotId;
        if (targetId == null || targetId.isBlank()) {
            if (currentStatus != DeploymentStatus.ACTIVE && activeOpt.isPresent() && !activeOpt.get().snapshotId().equals(dep.snapshotId())) {
                targetId = activeOpt.get().snapshotId();
            } else {
                targetId = release.listDeployments(dep.kbId()).stream()
                        .filter(d -> !d.id().equals(dep.id()) && !d.snapshotId().equals(dep.snapshotId()))
                        .filter(d -> DeploymentStatus.SUPERSEDED.name().equals(d.status()) || DeploymentStatus.ROLLED_BACK.name().equals(d.status()))
                        .map(Deployment::snapshotId).findFirst().orElse(null);
            }
        }
        if (targetId == null) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "没有可回滚的历史快照");
        }
        Snapshot target = builds.findSnapshot(targetId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "目标快照不存在"));
        if (!target.kbId().equals(dep.kbId())) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "目标快照不属于该知识空间");
        }
        SnapshotStatus targetStatus = SnapshotStatus.valueOf(target.status());
        if (targetStatus == SnapshotStatus.REJECTED) {
            throw new KbException(ErrorCode.EVAL_GATE_FAILED);
        }
        if (targetStatus != SnapshotStatus.VALIDATED && targetStatus != SnapshotStatus.PUBLISHED && targetStatus != SnapshotStatus.ROLLED_BACK) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "目标快照状态不可发布: " + target.status());
        }
        requireEvalPassed(target);
        requireIndexBuilt(dep.kbId(), targetId);
        Instant now = Instant.now();
        // 原记录 -> ROLLED_BACK 并写入 rolled_back_at；其他字段不动
        release.markRolledBack(dep.id(), now);
        if (activeOpt.isPresent() && !activeOpt.get().id().equals(dep.id())) {
            StateMachines.require(DeploymentStatus.valueOf(activeOpt.get().status()), DeploymentStatus.SUPERSEDED);
            release.markSuperseded(activeOpt.get().id());
        }
        transitionSnapshot(target, SnapshotStatus.PUBLISHED, now);
        if (!dep.snapshotId().equals(targetId)) {
            builds.findSnapshot(dep.snapshotId()).ifPresent(s -> {
                if (SnapshotStatus.PUBLISHED.name().equals(s.status())) {
                    transitionSnapshot(s, SnapshotStatus.ROLLED_BACK, now);
                }
            });
        }
        Deployment created = new Deployment(com.example.kb.common.Ids.newId(), dep.kbId(), targetId, release.nextVersion(dep.kbId()),
                DeploymentStatus.ACTIVE.name(), 100, false, actor.userId(), null, null, now, null, now);
        release.insertDeployment(created);
        activateSnapshotRevisions(target, now);
        switchAlias(dep.kbId(), targetId);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("rolledBackDeploymentId", dep.id());
        detail.put("newDeploymentId", created.id());
        detail.put("targetSnapshotId", targetId);
        audit.success(null, "ROLLBACK", detail);
        return created;
    }

    public Deployment setGray(String deploymentId, Integer grayRatio, Boolean dualRun, Actor actor) {
        Deployment dep = release.findDeployment(deploymentId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "发布记录不存在"));
        aclService.requireWriteKb(dep.kbId(), actor);
        if (!DeploymentStatus.GRAYING.name().equals(dep.status())) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "仅 GRAYING 状态可调整灰度");
        }
        int ratio = grayRatio == null ? dep.grayRatio() : Math.max(0, Math.min(100, grayRatio));
        boolean dual = dualRun == null ? dep.dualRun() : dualRun;
        release.updateGray(dep.id(), ratio, dual);
        return release.findDeployment(dep.id()).orElse(dep);
    }

    public Deployment pause(String deploymentId, Actor actor) {
        Deployment dep = release.findDeployment(deploymentId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "发布记录不存在"));
        aclService.requireWriteKb(dep.kbId(), actor);
        StateMachines.require(DeploymentStatus.valueOf(dep.status()), DeploymentStatus.PAUSED);
        release.updateStatus(dep.id(), DeploymentStatus.PAUSED.name(), Instant.now());
        return release.findDeployment(dep.id()).orElse(dep);
    }

    public Deployment resume(String deploymentId, Actor actor) {
        Deployment dep = release.findDeployment(deploymentId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "发布记录不存在"));
        aclService.requireWriteKb(dep.kbId(), actor);
        StateMachines.require(DeploymentStatus.valueOf(dep.status()), DeploymentStatus.GRAYING);
        release.updateStatus(dep.id(), DeploymentStatus.GRAYING.name(), Instant.now());
        return release.findDeployment(dep.id()).orElse(dep);
    }

    /** 把灰度/暂停中的发布转为 ACTIVE（承接全部流量），激活 revision 并切换别名。 */
    @Transactional
    public Deployment promote(String deploymentId, Actor actor) {
        Deployment dep = release.findDeployment(deploymentId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "发布记录不存在"));
        aclService.requireWriteKb(dep.kbId(), actor);
        DeploymentStatus st = DeploymentStatus.valueOf(dep.status());
        if (st != DeploymentStatus.GRAYING && st != DeploymentStatus.PAUSED) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "当前状态不可转正");
        }
        StateMachines.require(st, DeploymentStatus.ACTIVE);
        Snapshot snapshot = builds.findSnapshot(dep.snapshotId()).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "快照不存在"));
        SnapshotStatus snapStatus = SnapshotStatus.valueOf(snapshot.status());
        if (snapStatus == SnapshotStatus.REJECTED) {
            throw new KbException(ErrorCode.EVAL_GATE_FAILED);
        }
        if (snapStatus == SnapshotStatus.PURGED || snapStatus == SnapshotStatus.BUILDING || snapStatus == SnapshotStatus.FAILED) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "快照状态不可转正: " + snapshot.status());
        }
        requireEvalPassed(snapshot);
        requireIndexBuilt(dep.kbId(), dep.snapshotId());
        Instant now = Instant.now();
        release.currentActive(dep.kbId()).ifPresent(old -> {
            if (!old.id().equals(dep.id())) {
                StateMachines.require(DeploymentStatus.valueOf(old.status()), DeploymentStatus.SUPERSEDED);
                release.markSuperseded(old.id());
                if (!old.snapshotId().equals(dep.snapshotId())) {
                    builds.findSnapshot(old.snapshotId()).ifPresent(oldSnap ->
                            transitionSnapshot(oldSnap, SnapshotStatus.ROLLED_BACK, now));
                }
            }
        });
        transitionSnapshot(snapshot, SnapshotStatus.PUBLISHED, now);
        release.updateStatus(dep.id(), DeploymentStatus.ACTIVE.name(), now);
        release.updateGray(dep.id(), 100, false);
        activateSnapshotRevisions(snapshot, now);
        switchAlias(dep.kbId(), dep.snapshotId());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("deploymentId", dep.id());
        detail.put("snapshotId", dep.snapshotId());
        audit.success(null, "PUBLISH", detail);
        return release.findDeployment(dep.id()).orElse(dep);
    }

    public PageResult<Map<String, Object>> list(String kbId, Actor actor, PageQuery page) {
        aclService.requireReadKb(kbId, actor);
        List<Deployment> all = release.listDeployments(kbId);
        String activeId = release.currentActive(kbId).map(Deployment::id).orElse(null);
        String grayId = release.currentGraying(kbId).map(Deployment::id).orElse(null);
        int from = Math.min(all.size(), page.offset());
        int to = Math.min(all.size(), from + page.size());
        List<Map<String, Object>> items = new ArrayList<>();
        for (Deployment d : all.subList(from, to)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d.id());
            m.put("kbId", d.kbId());
            m.put("snapshotId", d.snapshotId());
            m.put("version", d.version());
            m.put("status", d.status());
            m.put("grayRatio", d.grayRatio());
            m.put("dualRun", d.dualRun());
            m.put("operator", d.operator());
            m.put("grayMetrics", d.grayMetrics());
            m.put("pausedAt", d.pausedAt());
            m.put("activatedAt", d.activatedAt());
            m.put("rolledBackAt", d.rolledBackAt());
            m.put("createdAt", d.createdAt());
            m.put("current", d.id().equals(activeId));
            m.put("graying", d.id().equals(grayId));
            items.add(m);
        }
        return PageResult.of(items, page, all.size());
    }

    public Routing resolveRouting(String kbId, Actor actor) {
        Deployment active = release.currentActive(kbId).orElse(null);
        Deployment graying = release.currentGraying(kbId).orElse(null);
        if (graying != null && !DeploymentStatus.GRAYING.name().equals(graying.status())) {
            graying = null; // PAUSED 状态的灰度不参与路由
        }
        String activeSnapshot = active == null ? null : active.snapshotId();
        if (graying == null) {
            return new Routing(active, null, activeSnapshot, null, false, false);
        }
        boolean dual = graying.dualRun();
        int hash = Hashing.stableHash((actor == null ? "" : actor.userId()) + kbId) % 100;
        boolean grayHit = !dual && hash < graying.grayRatio();
        if (grayHit) {
            return new Routing(active, graying, graying.snapshotId(), null, false, true);
        }
        if (dual) {
            return new Routing(active, graying, activeSnapshot, graying.snapshotId(), true, false);
        }
        return new Routing(active, graying, activeSnapshot, null, false, false);
    }

    public String activeVersionKey(String kbId) {
        Optional<Deployment> active = release.currentActive(kbId);
        Optional<Deployment> gray = release.currentGraying(kbId);
        String key = active.map(d -> d.id() + ":" + d.snapshotId()).orElse("none");
        if (gray.isPresent() && DeploymentStatus.GRAYING.name().equals(gray.get().status())) {
            key += "+" + gray.get().id() + ":" + gray.get().grayRatio() + ":" + gray.get().dualRun();
        }
        return key;
    }

    public Map<String, Object> dualRunCoverage(String kbId, Actor actor) {
        aclService.requireReadKb(kbId, actor);
        Routing routing = resolveRouting(kbId, actor);
        if (!routing.dualRun() || routing.graying() == null) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "当前没有双跑中的灰度发布");
        }
        Snapshot activeSnap = builds.findSnapshot(routing.active().snapshotId()).orElseThrow();
        Snapshot graySnap = builds.findSnapshot(routing.graying().snapshotId()).orElseThrow();
        Map<String, String> a = snapshotIndexer.targetRevisions(activeSnap);
        Map<String, String> b = snapshotIndexer.targetRevisions(graySnap);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("activeSnapshotId", activeSnap.id());
        out.put("shadowSnapshotId", graySnap.id());
        out.put("activeDocIds", a.keySet());
        out.put("shadowDocIds", b.keySet());
        out.put("sameDocumentScope", a.keySet().equals(b.keySet()));
        out.put("activeDocCount", a.size());
        out.put("shadowDocCount", b.size());
        return out;
    }

    /** B-08：评估灰度窗口指标，任一阈值超限就暂停该发布。 */
    public boolean evaluateGray(String kbId) {
        Optional<Deployment> grayingOpt = release.currentGraying(kbId);
        if (grayingOpt.isEmpty() || !DeploymentStatus.GRAYING.name().equals(grayingOpt.get().status())) {
            return false;
        }
        Deployment dep = grayingOpt.get();
        Instant since = Instant.now().minus(props.getDeploy().getGrayEvaluateWindow());
        // B-08：指标只统计灰度发布分组（命中灰度或路由到它的双跑流量），
        // 不和同一时间窗的基线 ACTIVE 流量混在一起。
        long total = queryRepo.countQueriesForDeploymentSince(dep.id(), since);
        if (total == 0) {
            return false;
        }
        long hits = queryRepo.countHitQueriesForDeploymentSince(dep.id(), since);
        double hitRate = (double) hits / total;
        double avgLatency = queryRepo.avgLatencyForDeploymentSince(dep.id(), since).orElse(0.0);
        long feedback = queryRepo.countFeedbackForDeploymentSince(dep.id(), since);
        long negative = queryRepo.countNegativeFeedbackForDeploymentSince(dep.id(), since);
        double negativeRate = feedback == 0 ? 0.0 : (double) negative / feedback;
        Double citationAccuracy = queryRepo.avgCitationAccuracyForSnapshotSince(dep.snapshotId(), since).orElse(null);
        Map<String, Object> dualRunMetrics = dualRunMetrics(dep.id(), since);
        List<String> reasons = new ArrayList<>();
        if (hitRate < props.getDeploy().getGrayMinHitRate()) {
            reasons.add("retrieval_hit_rate");
        }
        if (avgLatency > props.getDeploy().getGrayMaxAvgLatencyMs()) {
            reasons.add("avg_latency");
        }
        if (citationAccuracy != null && citationAccuracy < props.getDeploy().getGrayMinCitationAccuracy()) {
            reasons.add("citation_accuracy");
        }
        if (feedback > 0 && negativeRate > props.getDeploy().getGrayMaxNegativeFeedbackRate()) {
            reasons.add("negative_feedback_rate");
        }
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("windowSeconds", props.getDeploy().getGrayEvaluateWindow().toSeconds());
        metrics.put("queryCount", total);
        metrics.put("retrievalHitRate", rate(hits, total));
        metrics.put("avgLatencyMs", avgLatency);
        metrics.put("citationAccuracy", citationAccuracy == null ? null : citationAccuracy);
        metrics.put("negativeFeedbackRate", rate(negative, feedback));
        metrics.put("dualRun", dualRunMetrics);
        metrics.put("evaluatedAt", Instant.now().toString());
        if (!reasons.isEmpty()) {
            metrics.put("triggered", true);
            metrics.put("reasons", reasons);
            release.updateStatus(dep.id(), DeploymentStatus.PAUSED.name(), Instant.now());
            release.updateGrayMetrics(dep.id(), metrics, Instant.now());
            log.warn("gray deployment auto-paused kb={} deployment={} reasons={}", kbId, dep.id(), reasons);
            return true;
        }
        metrics.put("triggered", false);
        release.updateGrayMetrics(dep.id(), metrics, null);
        return false;
    }

    private Map<String, Object> dualRunMetrics(String deploymentId, Instant since) {
        List<Map<String, Object>> rows = queryRepo.listDualRunRowsForDeploymentSince(deploymentId, since);
        long queries = 0;
        long sameTop = 0;
        long degraded = 0;
        double overlapSum = 0.0;
        long overlapSamples = 0;
        for (Map<String, Object> row : rows) {
            try {
                Map<String, Object> doc = com.example.kb.common.Json.toMap(String.valueOf(row.get("stages_json")));
                Object stages = doc.get("stages");
                if (!(stages instanceof List<?> list)) {
                    continue;
                }
                for (Object o : list) {
                    if (!(o instanceof Map<?, ?> st) || !"dual_run".equals(String.valueOf(st.get("stage")))) {
                        continue;
                    }
                    queries++;
                    if (Boolean.TRUE.equals(st.get("degraded"))) {
                        degraded++;
                    }
                    if (Boolean.TRUE.equals(st.get("sameTopChunk"))) {
                        sameTop++;
                    }
                    if (st.get("overlap") instanceof Number n && st.get("shadowCandidates") instanceof Number sn && sn.doubleValue() > 0) {
                        overlapSum += Math.min(1.0, n.doubleValue() / sn.doubleValue());
                        overlapSamples++;
                    }
                }
            } catch (Exception ignored) {
                // 忽略格式不对的 trace 行
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("queries", queries);
        out.put("sameTopRate", rate(sameTop, queries));
        out.put("avgOverlap", overlapSamples == 0 ? null : overlapSum / overlapSamples);
        out.put("degradedQueries", degraded);
        return out;
    }

    private static Map<String, Object> rate(long numerator, long denominator) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("numerator", numerator);
        m.put("denominator", denominator);
        m.put("value", denominator == 0 ? null : (double) numerator / denominator);
        return m;
    }

    private void switchAlias(String kbId, String snapshotId) {
        String target = PgVectorIndex.tableName(kbId, snapshotId);
        release.upsertAlias(PgVectorIndex.aliasName(kbId), "VECTOR", target);
        String eventId = outboxService.enqueue(kbId, "ES_ALIAS_SWITCH", Map.of("kbId", kbId, "snapshotId", snapshotId));
        outboxDispatcher.dispatchEvent(eventId);
        cache.invalidateKb(kbId);
    }

    public static Duration window(KbProperties props) {
        return props.getDeploy().getGrayEvaluateWindow();
    }

    @SuppressWarnings("unused")
    private static String lexicalAlias(String kbId) {
        return EsLexicalIndex.aliasName(kbId);
    }
}
