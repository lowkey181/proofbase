package com.example.kb.build;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.domain.ArtifactStatus;
import com.example.kb.domain.BuildStatus;
import com.example.kb.domain.DeploymentStatus;
import com.example.kb.domain.RevisionStatus;
import com.example.kb.domain.SnapshotStatus;
import org.junit.jupiter.api.Test;

/** B-01：四个实体的状态机及其非法迁移。 */
class StateMachinesTest {

    @Test
    void revisionTransitions() {
        assertThat(StateMachines.canTransition(RevisionStatus.DRAFT, RevisionStatus.PARSED)).isTrue();
        assertThat(StateMachines.canTransition(RevisionStatus.PARSED, RevisionStatus.CHUNKED)).isTrue();
        assertThat(StateMachines.canTransition(RevisionStatus.CHUNKED, RevisionStatus.BUILT)).isTrue();
        assertThat(StateMachines.canTransition(RevisionStatus.FAILED, RevisionStatus.PARSED)).isTrue();
        assertIllegal(() -> StateMachines.require(RevisionStatus.DRAFT, RevisionStatus.BUILT));
        assertIllegal(() -> StateMachines.require(RevisionStatus.BUILT, RevisionStatus.DRAFT));
    }

    @Test
    void buildTaskTransitions() {
        assertThat(StateMachines.canTransition(BuildStatus.PENDING, BuildStatus.RUNNING)).isTrue();
        assertThat(StateMachines.canTransition(BuildStatus.RUNNING, BuildStatus.SUCCEEDED)).isTrue();
        assertThat(StateMachines.canTransition(BuildStatus.FAILED, BuildStatus.RUNNING)).isTrue();
        assertThat(StateMachines.canTransition(BuildStatus.PENDING, BuildStatus.CANCELLED)).isTrue();
        assertIllegal(() -> StateMachines.require(BuildStatus.SUCCEEDED, BuildStatus.RUNNING));
        assertIllegal(() -> StateMachines.require(BuildStatus.CANCELLED, BuildStatus.RUNNING));
    }

    @Test
    void snapshotTransitions() {
        assertThat(StateMachines.canTransition(SnapshotStatus.BUILDING, SnapshotStatus.VALIDATED)).isTrue();
        assertThat(StateMachines.canTransition(SnapshotStatus.BUILDING, SnapshotStatus.REJECTED)).isTrue();
        assertThat(StateMachines.canTransition(SnapshotStatus.VALIDATED, SnapshotStatus.PUBLISHED)).isTrue();
        assertThat(StateMachines.canTransition(SnapshotStatus.ROLLED_BACK, SnapshotStatus.PUBLISHED)).isTrue();
        assertThat(StateMachines.canTransition(SnapshotStatus.VALIDATED, SnapshotStatus.PURGED)).isTrue();
        assertThat(StateMachines.canTransition(SnapshotStatus.REJECTED, SnapshotStatus.PURGED)).isTrue();
        assertThat(StateMachines.canTransition(SnapshotStatus.FAILED, SnapshotStatus.PURGED)).isTrue();
        assertThat(StateMachines.canTransition(SnapshotStatus.PUBLISHED, SnapshotStatus.PURGED)).isTrue();
        assertThat(StateMachines.canTransition(SnapshotStatus.ROLLED_BACK, SnapshotStatus.PURGED)).isTrue();
        assertIllegal(() -> StateMachines.require(SnapshotStatus.PURGED, SnapshotStatus.PUBLISHED));
        assertIllegal(() -> StateMachines.require(SnapshotStatus.REJECTED, SnapshotStatus.PUBLISHED));
        assertIllegal(() -> StateMachines.require(SnapshotStatus.FAILED, SnapshotStatus.VALIDATED));
        assertIllegal(() -> StateMachines.require(SnapshotStatus.PUBLISHED, SnapshotStatus.VALIDATED));
    }

    @Test
    void artifactTransitions() {
        assertThat(StateMachines.canTransition(ArtifactStatus.CREATED, ArtifactStatus.VERIFIED)).isTrue();
        assertThat(StateMachines.canTransition(ArtifactStatus.VERIFIED, ArtifactStatus.PURGED)).isTrue();
        assertThat(StateMachines.canTransition(ArtifactStatus.VERIFIED, ArtifactStatus.INVALID)).isTrue();
        assertIllegal(() -> StateMachines.require(ArtifactStatus.PURGED, ArtifactStatus.VERIFIED));
        assertIllegal(() -> StateMachines.require(ArtifactStatus.INVALID, ArtifactStatus.VERIFIED));
    }

    @Test
    void deploymentTransitions() {
        assertThat(StateMachines.canTransition(DeploymentStatus.GRAYING, DeploymentStatus.ACTIVE)).isTrue();
        assertThat(StateMachines.canTransition(DeploymentStatus.GRAYING, DeploymentStatus.PAUSED)).isTrue();
        assertThat(StateMachines.canTransition(DeploymentStatus.PAUSED, DeploymentStatus.GRAYING)).isTrue();
        assertThat(StateMachines.canTransition(DeploymentStatus.PAUSED, DeploymentStatus.ACTIVE)).isTrue();
        assertThat(StateMachines.canTransition(DeploymentStatus.ACTIVE, DeploymentStatus.SUPERSEDED)).isTrue();
        assertThat(StateMachines.canTransition(DeploymentStatus.ACTIVE, DeploymentStatus.ROLLED_BACK)).isTrue();
        assertIllegal(() -> StateMachines.require(DeploymentStatus.SUPERSEDED, DeploymentStatus.PAUSED));
        assertIllegal(() -> StateMachines.require(DeploymentStatus.SUPERSEDED, DeploymentStatus.ACTIVE));
        assertIllegal(() -> StateMachines.require(DeploymentStatus.ROLLED_BACK, DeploymentStatus.GRAYING));
    }

    private static void assertIllegal(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(KbException.class)
                .extracting(e -> ((KbException) e).code())
                .isEqualTo(ErrorCode.BUILD_STATE_INVALID);
    }
}
