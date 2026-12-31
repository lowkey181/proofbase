package com.example.kb.chunk;

/** 策略落库前产出的单个分块。parentOrdinal 把子分块草稿关联到父分块草稿。 */
public record ChunkDraft(int ordinal, String content, String sectionPath, Integer pageNo, Integer parentOrdinal,
                         int tokenCount) {
}
