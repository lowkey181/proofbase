package com.example.kb.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class QueryRepositoryChunkStatsTest {

    @Test
    void returnsZeroAndNullTimestampWhenChunkHasNoCitations() {
        Db db = mock(Db.class);
        Map<String, Object> row = new HashMap<>();
        row.put("cited_count", 0L);
        row.put("last_cited_at", null);
        when(db.row(anyString(), any(Object[].class))).thenReturn(Optional.of(row));

        Map<String, Object> stats = new QueryRepository(db).chunkCitationStats("chunk-1");

        assertThat(stats).containsEntry("cited_count", 0L);
        assertThat(stats.get("last_cited_at")).isNull();
    }

    @Test
    void returnsCitationCountAndLatestTimestampWhenChunkWasCited() {
        Db db = mock(Db.class);
        Timestamp citedAt = Timestamp.from(Instant.parse("2026-12-30T10:15:30Z"));
        Map<String, Object> row = new HashMap<>();
        row.put("cited_count", 3L);
        row.put("last_cited_at", citedAt);
        when(db.row(anyString(), any(Object[].class))).thenReturn(Optional.of(row));

        Map<String, Object> stats = new QueryRepository(db).chunkCitationStats("chunk-1");

        assertThat(stats).containsEntry("cited_count", 3L);
        assertThat(stats.get("last_cited_at")).isEqualTo(citedAt);
    }
}
