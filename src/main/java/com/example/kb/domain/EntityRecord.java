package com.example.kb.domain;

import java.time.Instant;
import java.util.List;

public record EntityRecord(String id, String kbId, String canonicalName, String normalizedName, List<String> aliases,
                           String type, String mergedIntoId, Instant createdAt, Instant updatedAt) {
}
