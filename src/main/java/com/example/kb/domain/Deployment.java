package com.example.kb.domain;

import java.time.Instant;
import java.util.Map;

public record Deployment(String id, String kbId, String snapshotId, int version, String status, int grayRatio,
                         boolean dualRun, String operator, Map<String, Object> grayMetrics, Instant pausedAt,
                         Instant activatedAt, Instant rolledBackAt, Instant createdAt) {
}
