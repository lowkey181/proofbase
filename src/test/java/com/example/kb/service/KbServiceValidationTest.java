package com.example.kb.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.OutboxRepository;
import com.example.kb.security.AclService;
import com.example.kb.security.AuditService;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class KbServiceValidationTest {

    private KbService service() {
        return new KbService(mock(CatalogRepository.class), mock(AclService.class), mock(AuditService.class),
                mock(OutboxRepository.class));
    }

    @Test
    void rejectsUnknownStrategyAndInvalidChunkConfig() {
        Actor actor = new Actor("alice", Set.of("admin"));
        assertThatThrownBy(() -> service().create("kb", null, "NO_SUCH", null, actor))
                .isInstanceOf(KbException.class)
                .satisfies(e -> assertThat(((KbException) e).code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
        assertThatThrownBy(() -> service().create("kb", null, null, Map.of("unknownKey", 1), actor))
                .isInstanceOf(KbException.class);
        assertThatThrownBy(() -> service().create("kb", null, null, Map.of("overlapRatio", 0.9), actor))
                .isInstanceOf(KbException.class);
        assertThatThrownBy(() -> service().create("kb", null, null, Map.of("windowTokens", -1), actor))
                .isInstanceOf(KbException.class);
        assertThatThrownBy(() -> service().create("a".repeat(201), null, null, null, actor))
                .isInstanceOf(KbException.class)
                .satisfies(e -> assertThat(((KbException) e).code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
    }
}
