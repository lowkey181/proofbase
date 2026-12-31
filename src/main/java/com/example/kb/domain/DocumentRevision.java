package com.example.kb.domain;

import java.time.Instant;
import java.util.Map;

public record DocumentRevision(String id, String documentId, int version, String status, String createdBy,
                               Instant createdAt, Instant updatedAt, String parseStatus, String parseError,
                               Integer pageCount, ParsedDocument parsed, Map<String, Object> parseMeta) {
}
