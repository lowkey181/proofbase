package com.example.kb.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record Kb(String id, String name, String ownerId, List<AclEntry> acl, String defaultStrategy,
                 Map<String, Object> chunkConfig, String description, Instant createdAt, Instant updatedAt) {
}
