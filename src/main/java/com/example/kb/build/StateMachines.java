package com.example.kb.build;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.domain.ArtifactStatus;
import com.example.kb.domain.BuildStatus;
import com.example.kb.domain.DeploymentStatus;
import com.example.kb.domain.RevisionStatus;
import com.example.kb.domain.SnapshotStatus;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** B-01 revision、构建任务、快照、产物和发布的显式状态机（规范 11.3）。 */
public final class StateMachines {

    private static final Map<RevisionStatus, Set<RevisionStatus>> REVISION = new EnumMap<>(RevisionStatus.class);
    private static final Map<BuildStatus, Set<BuildStatus>> BUILD = new EnumMap<>(BuildStatus.class);
    private static final Map<SnapshotStatus, Set<SnapshotStatus>> SNAPSHOT = new EnumMap<>(SnapshotStatus.class);
    private static final Map<ArtifactStatus, Set<ArtifactStatus>> ARTIFACT = new EnumMap<>(ArtifactStatus.class);
    private static final Map<DeploymentStatus, Set<DeploymentStatus>> DEPLOYMENT = new EnumMap<>(DeploymentStatus.class);

    static {
        REVISION.put(RevisionStatus.DRAFT, EnumSet.of(RevisionStatus.PARSED, RevisionStatus.FAILED));
        REVISION.put(RevisionStatus.PARSED, EnumSet.of(RevisionStatus.CHUNKED, RevisionStatus.FAILED));
        REVISION.put(RevisionStatus.CHUNKED, EnumSet.of(RevisionStatus.BUILT, RevisionStatus.FAILED, RevisionStatus.PARSED));
        REVISION.put(RevisionStatus.BUILT, EnumSet.of(RevisionStatus.PARSED, RevisionStatus.CHUNKED));
        REVISION.put(RevisionStatus.FAILED, EnumSet.of(RevisionStatus.DRAFT, RevisionStatus.PARSED));

        BUILD.put(BuildStatus.PENDING, EnumSet.of(BuildStatus.RUNNING, BuildStatus.CANCELLED));
        BUILD.put(BuildStatus.RUNNING, EnumSet.of(BuildStatus.SUCCEEDED, BuildStatus.FAILED, BuildStatus.CANCELLED));
        BUILD.put(BuildStatus.FAILED, EnumSet.of(BuildStatus.RUNNING));
        BUILD.put(BuildStatus.SUCCEEDED, EnumSet.noneOf(BuildStatus.class));
        BUILD.put(BuildStatus.CANCELLED, EnumSet.noneOf(BuildStatus.class));

        SNAPSHOT.put(SnapshotStatus.BUILDING, EnumSet.of(SnapshotStatus.VALIDATED, SnapshotStatus.REJECTED, SnapshotStatus.FAILED));
        SNAPSHOT.put(SnapshotStatus.VALIDATED, EnumSet.of(SnapshotStatus.PUBLISHED, SnapshotStatus.PURGED));
        SNAPSHOT.put(SnapshotStatus.REJECTED, EnumSet.of(SnapshotStatus.PURGED));
        SNAPSHOT.put(SnapshotStatus.FAILED, EnumSet.of(SnapshotStatus.PURGED));
        SNAPSHOT.put(SnapshotStatus.PUBLISHED, EnumSet.of(SnapshotStatus.ROLLED_BACK, SnapshotStatus.PURGED));
        SNAPSHOT.put(SnapshotStatus.ROLLED_BACK, EnumSet.of(SnapshotStatus.PUBLISHED, SnapshotStatus.PURGED));
        SNAPSHOT.put(SnapshotStatus.PURGED, EnumSet.noneOf(SnapshotStatus.class));

        ARTIFACT.put(ArtifactStatus.CREATED, EnumSet.of(ArtifactStatus.VERIFIED, ArtifactStatus.INVALID));
        ARTIFACT.put(ArtifactStatus.VERIFIED, EnumSet.of(ArtifactStatus.PURGED, ArtifactStatus.INVALID));
        ARTIFACT.put(ArtifactStatus.INVALID, EnumSet.noneOf(ArtifactStatus.class));
        ARTIFACT.put(ArtifactStatus.PURGED, EnumSet.noneOf(ArtifactStatus.class));

        // 发布（deployment）：创建不算状态迁移，下面列出的边才是合法迁移。
        DEPLOYMENT.put(DeploymentStatus.ACTIVE, EnumSet.of(DeploymentStatus.SUPERSEDED, DeploymentStatus.ROLLED_BACK));
        DEPLOYMENT.put(DeploymentStatus.GRAYING, EnumSet.of(DeploymentStatus.ACTIVE, DeploymentStatus.PAUSED, DeploymentStatus.ROLLED_BACK));
        DEPLOYMENT.put(DeploymentStatus.PAUSED, EnumSet.of(DeploymentStatus.GRAYING, DeploymentStatus.ACTIVE, DeploymentStatus.ROLLED_BACK));
        DEPLOYMENT.put(DeploymentStatus.SUPERSEDED, EnumSet.noneOf(DeploymentStatus.class));
        DEPLOYMENT.put(DeploymentStatus.ROLLED_BACK, EnumSet.noneOf(DeploymentStatus.class));
    }

    private StateMachines() {
    }

    public static boolean canTransition(RevisionStatus from, RevisionStatus to) {
        return allowed(REVISION, from, to);
    }

    public static boolean canTransition(BuildStatus from, BuildStatus to) {
        return allowed(BUILD, from, to);
    }

    public static boolean canTransition(SnapshotStatus from, SnapshotStatus to) {
        return allowed(SNAPSHOT, from, to);
    }

    public static boolean canTransition(ArtifactStatus from, ArtifactStatus to) {
        return allowed(ARTIFACT, from, to);
    }

    public static boolean canTransition(DeploymentStatus from, DeploymentStatus to) {
        return allowed(DEPLOYMENT, from, to);
    }

    private static <E extends Enum<E>> boolean allowed(Map<E, Set<E>> map, E from, E to) {
        if (from == null || to == null) {
            return false;
        }
        return map.getOrDefault(from, Set.of()).contains(to);
    }

    public static void require(RevisionStatus from, RevisionStatus to) {
        if (!canTransition(from, to)) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "revision 状态不允许 " + from + " -> " + to);
        }
    }

    public static void require(BuildStatus from, BuildStatus to) {
        if (!canTransition(from, to)) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "build_task 状态不允许 " + from + " -> " + to);
        }
    }

    public static void require(SnapshotStatus from, SnapshotStatus to) {
        if (!canTransition(from, to)) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "snapshot 状态不允许 " + from + " -> " + to);
        }
    }

    public static void require(ArtifactStatus from, ArtifactStatus to) {
        if (!canTransition(from, to)) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "artifact 状态不允许 " + from + " -> " + to);
        }
    }

    public static void require(DeploymentStatus from, DeploymentStatus to) {
        if (!canTransition(from, to)) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "deployment 状态不允许 " + from + " -> " + to);
        }
    }
}
