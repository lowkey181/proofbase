package com.example.kb.domain;

import java.time.Instant;
import java.util.Map;

public record BuildTask(String id, String kbId, String snapshotId, String mode, String status, String stage,
                        Map<String, Object> checkpoint, String errorCode, String errorMessage, String createdBy,
                        Instant createdAt, Instant updatedAt) {
}
