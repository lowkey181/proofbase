package com.example.kb.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record DocumentRecord(String id, String kbId, String title, String sourceUri, String sourceName,
                             String fileType, List<String> tags, List<AclEntry> acl, String activeRevisionId,
                             Instant deletedAt, String createdBy, Instant createdAt, Instant updatedAt,
                             Instant indexedAt, String indexRevisionId, String indexSnapshotId,
                             Map<String, Object> metadata) {
}
