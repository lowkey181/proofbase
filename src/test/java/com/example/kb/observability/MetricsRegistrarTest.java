package com.example.kb.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.kb.config.KbProperties;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.OpsRepository;
import com.example.kb.repository.OutboxRepository;
import com.example.kb.repository.QueryRepository;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MetricsRegistrarTest {

    private MetricsRegistrar registrar(OutboxRepository outbox) {
        return new MetricsRegistrar(mock(MetricsService.class), outbox, mock(CatalogRepository.class),
                mock(ContentRepository.class), mock(OpsRepository.class), mock(QueryRepository.class), new KbProperties());
    }

    @Test
    void indexLagIsZeroWhenNothingIsPending() {
        OutboxRepository outbox = mock(OutboxRepository.class);
        when(outbox.oldestPendingCreatedAt()).thenReturn(Optional.empty());
        when(outbox.oldestRetriedPendingUpdatedAt()).thenReturn(Optional.empty());
        MetricsRegistrar registrar = registrar(outbox);
        assertThat(registrar.indexLag()).isZero();
        assertThat(registrar.sourceToQueueLag()).isZero();
        assertThat(registrar.queueToIndexLag()).isZero();
    }

    @Test
    void indexLagTracksOldestPendingAndQueueLagTracksRetriedEvents() {
        OutboxRepository outbox = mock(OutboxRepository.class);
        when(outbox.oldestPendingCreatedAt()).thenReturn(Optional.of(Instant.now().minusSeconds(120)));
        when(outbox.oldestRetriedPendingUpdatedAt()).thenReturn(Optional.of(Instant.now().minusSeconds(30)));
        MetricsRegistrar registrar = registrar(outbox);
        assertThat(registrar.indexLag()).isBetween(115.0, 130.0);
        assertThat(registrar.sourceToQueueLag()).isBetween(115.0, 130.0);
        assertThat(registrar.queueToIndexLag()).isBetween(25.0, 35.0);
    }

    @Test
    void citationAccuracyComesFromLatestConclusiveEvalRun() {
        OutboxRepository outbox = mock(OutboxRepository.class);
        QueryRepository query = mock(QueryRepository.class);
        MetricsRegistrar registrar = new MetricsRegistrar(mock(MetricsService.class), outbox, mock(CatalogRepository.class),
                mock(ContentRepository.class), mock(OpsRepository.class), query, new KbProperties());
        when(query.latestCitationAccuracy(null)).thenReturn(Optional.of(0.8));
        assertThat(registrar.citationAccuracy()).isEqualTo(0.8);
        when(query.latestCitationAccuracy(null)).thenReturn(Optional.empty());
        assertThat(registrar.citationAccuracy()).isNaN();
    }
}
