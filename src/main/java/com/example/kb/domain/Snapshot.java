package com.example.kb.domain;

import java.time.Instant;
import java.util.Map;

public record Snapshot(String id, String kbId, String buildTaskId, String status, int chunkCount, int docCount,
                       Map<String, Object> metrics, Instant createdAt, Instant updatedAt) {
}
