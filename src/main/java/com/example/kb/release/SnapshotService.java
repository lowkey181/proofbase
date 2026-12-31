package com.example.kb.release;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.common.PageQuery;
import com.example.kb.common.PageResult;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.Deployment;
import com.example.kb.domain.Snapshot;
import com.example.kb.index.consistency.OutboxDispatcher;
import com.example.kb.index.consistency.OutboxService;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.EvalRepository;
import com.example.kb.repository.ReleaseRepository;
import com.example.kb.security.AclService;
import com.example.kb.security.AuditService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 快照列表、评测门禁查看和生命周期清理（B-01/11.3 产物 VERIFIED -> PURGED）。
 * 处于活跃或灰度/暂停发布的快照不会被清理。
 */
@Service
public class SnapshotService {

    private static final Logger log = LoggerFactory.getLogger(SnapshotService.class);

    private final BuildRepository builds;
    private final ReleaseRepository release;
    private final EvalRepository evalRepo;
    private final AclService aclService;
    private final OutboxService outbox;
    private final OutboxDispatcher dispatcher;
    private final AuditService audit;
    private final KbProperties props;

    public SnapshotService(BuildRepository builds, ReleaseRepository release, EvalRepository evalRepo,
                           AclService aclService, OutboxService outbox, OutboxDispatcher dispatcher,
                           AuditService audit, KbProperties props) {
        this.builds = builds;
        this.release = release;
        this.evalRepo = evalRepo;
        this.aclService = aclService;
        this.outbox = outbox;
        this.dispatcher = dispatcher;
        this.audit = audit;
        this.props = props;
    }

    public PageResult<Map<String, Object>> listByKb(String kbId, Actor actor, PageQuery page) {
        aclService.requireReadKb(kbId, actor);
        List<Snapshot> all = builds.listSnapshotsByKb(kbId);
        int from = Math.min(all.size(), page.offset());
        int to = Math.min(all.size(), page.offset() + page.size());
        List<Deployment> deployments = release.listDeployments(kbId);
        String activeSnap = deployments.stream().filter(d -> "ACTIVE".equals(d.status())).map(Deployment::snapshotId).findFirst().orElse(null);
        String graySnap = deployments.stream().filter(d -> "GRAYING".equals(d.status()) || "PAUSED".equals(d.status()))
                .map(Deployment::snapshotId).findFirst().orElse(null);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Snapshot s : all.subList(from, to)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.id());
            m.put("kbId", s.kbId());
            m.put("buildTaskId", s.buildTaskId());
            m.put("status", s.status());
            m.put("chunkCount", s.chunkCount());
            m.put("docCount", s.docCount());
            m.put("createdAt", s.createdAt());
            m.put("updatedAt", s.updatedAt());
            m.put("metrics", s.metrics());
            m.put("active", s.id().equals(activeSnap));
            m.put("graying", s.id().equals(graySnap));
            m.put("purged", "PURGED".equals(s.status()) || (s.metrics() != null && Boolean.TRUE.equals(s.metrics().get("purged"))));
            Object eval = s.metrics() == null ? null : s.metrics().get("eval");
            if (eval instanceof Map<?, ?> em) {
                Object gate = em.get("gate");
                m.put("evalGate", gate);
            }
            items.add(m);
        }
        return PageResult.of(items, page, all.size());
    }

    public Map<String, Object> evalResult(String snapshotId, Actor actor) {
        Snapshot snap = builds.findSnapshot(snapshotId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "快照不存在"));
        aclService.requireReadKb(snap.kbId(), actor);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("snapshotId", snap.id());
        out.put("kbId", snap.kbId());
        out.put("status", snap.status());
        out.put("eval", snap.metrics() == null ? null : snap.metrics().get("eval"));
        Map<String, Object> latest = evalRepo.findLatestRunBySnapshot(snapshotId).orElse(null);
        if (latest != null) {
            latest.put("metrics", latest.get("metrics_json") == null ? null
                    : com.example.kb.common.Json.toMap(String.valueOf(latest.get("metrics_json"))));
            latest.remove("metrics_json");
        }
        out.put("latestRun", latest);
        return out;
    }

    public Map<String, Object> purge(String snapshotId, Actor actor) {
        Snapshot snap = builds.findSnapshot(snapshotId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "快照不存在"));
        aclService.requireAdminKb(snap.kbId(), actor);
        return purgeInternal(snap, "SNAPSHOT_PURGE");
    }

    private Map<String, Object> purgeInternal(Snapshot snap, String changeType) {
        if ("BUILDING".equals(snap.status())) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "构建中的快照不可清理");
        }
        if ("PURGED".equals(snap.status()) || (snap.metrics() != null && Boolean.TRUE.equals(snap.metrics().get("purged")))) {
            Map<String, Object> already = new LinkedHashMap<>();
            already.put("snapshotId", snap.id());
            already.put("purged", true);
            already.put("alreadyPurged", true);
            return already;
        }
        for (Deployment d : release.listDeployments(snap.kbId())) {
            if (d.snapshotId().equals(snap.id())
                    && ("ACTIVE".equals(d.status()) || "GRAYING".equals(d.status()) || "PAUSED".equals(d.status()))) {
                throw new KbException(ErrorCode.BUILD_STATE_INVALID, "当前生效或灰度中的快照不可清理");
            }
        }
        String eventId = outbox.enqueue(snap.kbId() + "|" + snap.id(), "SNAPSHOT_PURGE",
                Map.of("kbId", snap.kbId(), "snapshotId", snap.id()));
        boolean delivered = dispatcher.dispatchEvent(eventId);
        Snapshot refreshed = builds.findSnapshot(snap.id()).orElse(snap);
        boolean purged = delivered && "PURGED".equals(refreshed.status());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("snapshotId", snap.id());
        detail.put("kbId", snap.kbId());
        detail.put("delivered", delivered);
        detail.put("purged", purged);
        if (purged) {
            audit.success(null, changeType, detail);
        } else {
            audit.failure(null, changeType, "snapshot purge event not delivered", detail);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("snapshotId", snap.id());
        out.put("kbId", snap.kbId());
        out.put("purged", purged);
        out.put("eventId", eventId);
        return out;
    }

    @Scheduled(fixedDelayString = "${kb.build.snapshot-cleanup-interval-ms:86400000}",
            initialDelayString = "${kb.build.snapshot-cleanup-interval-ms:86400000}")
    public void purgeExpired() {
        if (!props.getBuild().isSnapshotCleanupEnabled()) {
            return;
        }
        Instant cutoff = Instant.now().minus(props.getBuild().getSnapshotRetention());
        for (Snapshot snap : builds.listSnapshotsOlderThan(cutoff)) {
            try {
                purgeInternal(snap, "SNAPSHOT_PURGE_EXPIRED");
            } catch (KbException e) {
                log.debug("snapshot {} not purged: {}", snap.id(), e.getMessage());
            } catch (Exception e) {
                log.warn("snapshot purge failed id={} error={}", snap.id(), e.getMessage());
            }
        }
    }
}
