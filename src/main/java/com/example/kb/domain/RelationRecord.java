package com.example.kb.domain;

import java.time.Instant;

public record RelationRecord(String id, String kbId, String sourceId, String targetId, String type, String direction,
                             String sourceChunkId, double confidence, String reviewStatus, String extractionChannel,
                             String snapshotId, Instant createdAt, Instant updatedAt) {
}
