package com.example.kb.domain;

/** K-09 预定义关系类型；每种类型的方向语义由枚举固定。 */
public enum RelationType {
    PART_OF("A 是 B 的一部分"),
    DEPENDS_ON("A 依赖 B"),
    CAUSES("A 导致 B"),
    DEFINED_AS("A 被定义为 B"),
    BELONGS_TO("A 属于 B");

    private final String semantics;

    RelationType(String semantics) {
        this.semantics = semantics;
    }

    public String semantics() {
        return semantics;
    }
}
