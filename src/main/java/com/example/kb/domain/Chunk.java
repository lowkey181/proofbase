package com.example.kb.domain;

import java.time.Instant;
import java.util.List;

public record Chunk(String id, String revisionId, String documentId, String kbId, int ordinal, String content,
                    int tokenCount, String embeddingModel, String embeddingVersion, String strategyName,
                    String strategyVersion, String sectionPath, Integer pageNo, String parentChunkId,
                    List<AclEntry> acl, String sourceUri, Integer docVersion, Instant createdAt) {
}
