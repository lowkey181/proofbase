package com.example.kb.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.repository.OutboxRepository;
import com.example.kb.repository.OpsRepository;
import com.example.kb.security.AuditService;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class OpsServiceTest {

    @Test
    void deadLetterReasonsAreCategorized() {
        assertThat(OpsService.reasonCategory("Elasticsearch 不可用: ConnectException")).isEqualTo("DEPENDENCY_UNAVAILABLE");
        assertThat(OpsService.reasonCategory("request timed out")).isEqualTo("TIMEOUT");
        assertThat(OpsService.reasonCategory("HTTP 400 malformed query")).isEqualTo("CLIENT_ERROR");
        assertThat(OpsService.reasonCategory("HTTP 503 unavailable")).isEqualTo("SERVER_ERROR");
        assertThat(OpsService.reasonCategory(null)).isEqualTo("UNKNOWN");
    }

    private static Map<String, Object> deadLetter(String id, String eventId, Object resolvedAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", id);
        row.put("event_id", eventId);
        row.put("resolved_at", resolvedAt);
        return row;
    }

    private static OpsService opsService(OutboxRepository outboxRepo, AuditService audit) {
        return opsService(mock(OpsRepository.class), outboxRepo, audit);
    }

    private static OpsService opsService(OpsRepository ops, OutboxRepository outboxRepo, AuditService audit) {
        return new OpsService(ops, outboxRepo, null, null, null, null, audit,
                null, null, null, null, null, null, null);
    }

    private static Map<String, Object> diff(String id, String status) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", id);
        row.put("status", status);
        row.put("store_type", "VECTOR");
        row.put("snapshot_id", "snap-1");
        row.put("document_id", "doc-1");
        return row;
    }

    @Test
    void dismissDeadLetterResolvesWithoutRedeliveryAndAudits() {
        OutboxRepository repo = mock(OutboxRepository.class);
        AuditService audit = mock(AuditService.class);
        when(repo.findDeadLetter("dl-1")).thenReturn(Optional.of(deadLetter("dl-1", "evt-1", null)));
        when(repo.findEvent("evt-1")).thenReturn(Optional.of(Map.of("id", "evt-1", "event_type", "RECONCILE_REPAIR")));
        Actor actor = new Actor("alice", Set.of("ops"));

        Map<String, Object> result = opsService(repo, audit).dismissDeadLetter("dl-1", "旧快照维度不兼容", actor);

        assertThat(result.get("status")).isEqualTo("DISMISSED");
        assertThat(result.get("deadLetterId")).isEqualTo("dl-1");
        verify(repo).resolveDeadLetter("dl-1", "DISMISSED:alice:旧快照维度不兼容");
        verify(audit).success(isNull(), eq("DISMISS"), any());
    }

    @Test
    void dismissDeadLetterRejectsAlreadyResolvedRow() {
        OutboxRepository repo = mock(OutboxRepository.class);
        when(repo.findDeadLetter("dl-1")).thenReturn(Optional.of(deadLetter("dl-1", "evt-1", "2026-12-30T00:00:00Z")));
        OpsService service = opsService(repo, mock(AuditService.class));

        assertThatThrownBy(() -> service.dismissDeadLetter("dl-1", null, new Actor("alice", Set.of("ops"))))
                .isInstanceOf(KbException.class)
                .satisfies(e -> assertThat(((KbException) e).code()).isEqualTo(ErrorCode.BUILD_STATE_INVALID));
    }

    @Test
    void ignoreDiffMarksOpenDiffIgnoredAndAudits() {
        OpsRepository ops = mock(OpsRepository.class);
        AuditService audit = mock(AuditService.class);
        when(ops.findDiff("diff-1")).thenReturn(Optional.of(diff("diff-1", "OPEN")));

        Map<String, Object> result = opsService(ops, mock(OutboxRepository.class), audit)
                .ignoreDiff("diff-1", "旧快照已废弃", new Actor("alice", Set.of("ops")));

        assertThat(result.get("ignored")).isEqualTo(true);
        assertThat(result.get("status")).isEqualTo("IGNORED");
        verify(ops).markDiffIgnored("diff-1");
        verify(audit).success(eq("doc-1"), eq("IGNORE_DIFF"), any());
    }

    @Test
    void ignoreDiffIsIdempotentAndRejectsRepairedDiff() {
        OpsRepository ops = mock(OpsRepository.class);
        AuditService audit = mock(AuditService.class);
        when(ops.findDiff("ignored")).thenReturn(Optional.of(diff("ignored", "IGNORED")));
        when(ops.findDiff("repaired")).thenReturn(Optional.of(diff("repaired", "REPAIRED")));
        OpsService service = opsService(ops, mock(OutboxRepository.class), audit);
        Actor actor = new Actor("alice", Set.of("ops"));

        assertThat(service.ignoreDiff("ignored", null, actor)).containsEntry("alreadyIgnored", true);
        verify(ops, never()).markDiffIgnored("ignored");
        assertThatThrownBy(() -> service.ignoreDiff("repaired", null, actor))
                .isInstanceOf(KbException.class)
                .satisfies(e -> assertThat(((KbException) e).code()).isEqualTo(ErrorCode.BUILD_STATE_INVALID));
    }

    @Test
    void ignoreDiffBatchContinuesAfterMissingId() {
        OpsRepository ops = mock(OpsRepository.class);
        when(ops.findDiff("diff-1")).thenReturn(Optional.of(diff("diff-1", "OPEN")));
        when(ops.findDiff("missing")).thenReturn(Optional.empty());
        OpsService service = opsService(ops, mock(OutboxRepository.class), mock(AuditService.class));

        Map<String, Object> result = service.ignoreDiffBatch(List.of("diff-1", "missing"), null, new Actor("alice", Set.of("ops")));

        assertThat(result.get("total")).isEqualTo(2);
        assertThat(result.get("ignored")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("results");
        assertThat(items.get(0).get("status")).isEqualTo("IGNORED");
        assertThat(items.get(1).get("status")).isEqualTo("ERROR");
    }

    @Test
    void dismissBatchContinuesAfterInvalidId() {
        OutboxRepository repo = mock(OutboxRepository.class);
        AuditService audit = mock(AuditService.class);
        when(repo.findDeadLetter("dl-1")).thenReturn(Optional.of(deadLetter("dl-1", "evt-1", null)));
        when(repo.findDeadLetter("missing")).thenReturn(Optional.empty());
        when(repo.findEvent("evt-1")).thenReturn(Optional.of(Map.of("id", "evt-1", "event_type", "RECONCILE_REPAIR")));

        Map<String, Object> result = opsService(repo, audit).dismissBatch(List.of("dl-1", "missing"), null, new Actor("alice", Set.of("ops")));

        assertThat(result.get("total")).isEqualTo(2);
        assertThat(result.get("dismissed")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("results");
        assertThat(items.get(0).get("status")).isEqualTo("DISMISSED");
        assertThat(items.get(1).get("status")).isEqualTo("ERROR");
    }
}
