package com.example.kb.index;

import com.example.kb.domain.Chunk;
import java.time.Instant;
import java.util.List;

/** 一个可建索引的分块，带向量和用于过滤的文档级元数据。 */
public record IndexEntry(Chunk chunk, float[] embedding, List<String> tags, Instant updatedAt) {
}
