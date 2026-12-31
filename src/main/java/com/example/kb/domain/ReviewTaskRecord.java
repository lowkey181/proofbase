package com.example.kb.domain;

import java.time.Instant;
import java.util.Map;

public record ReviewTaskRecord(String id, String type, String targetType, String targetId, Map<String, Object> payload,
                               String status, String decision, String operator, String comment, Instant createdAt,
                               Instant resolvedAt) {
}
