package com.example.kb.graph;

import com.example.kb.domain.RelationType;

/**
 * K-04 direction validation: checks whether a candidate relation direction agrees with the semantics fixed by
 * RelationType (e.g. CAUSES: A 导致 B; passive "A 被 B 导致" means CAUSES(B, A)). Used to flag direction errors
 * in extraction and in quality evaluation.
 */
public final class DirectionValidator {

    private DirectionValidator() {
    }

    public static boolean valid(String sentence, String sourceName, String targetName, RelationType type) {
        if (sentence == null || sourceName == null || targetName == null || type == null) {
            return true;
        }
        String s = sentence.replaceAll("\\s+", "");
        String src = sourceName.replaceAll("\\s+", "");
        String tgt = targetName.replaceAll("\\s+", "");
        if (src.isEmpty() || tgt.isEmpty()) {
            return true;
        }
        switch (type) {
            case CAUSES -> {
                if (s.contains(src + "被" + tgt) || s.contains(src + "由" + tgt)) {
                    return false;
                }
                if (s.contains(tgt + "导致" + src) || s.contains(tgt + "引起" + src) || s.contains(tgt + "造成" + src)) {
                    return false;
                }
                if (s.contains(src + "导致" + tgt) || s.contains(src + "引起" + tgt) || s.contains(src + "造成" + tgt)
                        || s.contains(tgt + "被" + src + "导致") || s.contains(tgt + "由" + src + "导致")
                        || s.contains(tgt + "由" + src + "引起") || s.contains(tgt + "被" + src + "引起")) {
                    return true;
                }
            }
            case DEPENDS_ON -> {
                if (s.contains(src + "被" + tgt) || s.contains(src + "由" + tgt)) {
                    return false;
                }
                if (s.contains(tgt + "依赖" + src) || s.contains(tgt + "需要" + src)) {
                    return false;
                }
                if (s.contains(src + "依赖" + tgt) || s.contains(src + "需要" + tgt) || s.contains(tgt + "被" + src + "依赖")) {
                    return true;
                }
            }
            case PART_OF -> {
                if (s.contains(src + "包含" + tgt) || s.contains(src + "包括" + tgt) || s.contains(src + "由" + tgt + "组成")) {
                    return false;
                }
                if (s.contains(tgt + "是" + src + "的") || s.contains(tgt + "属于" + src)) {
                    return false;
                }
                if (s.contains(src + "是" + tgt + "的") || s.contains(src + "属于" + tgt) || s.contains(src + "被" + tgt + "包含")
                        || s.contains(tgt + "包含" + src) || s.contains(tgt + "包括" + src) || s.contains(tgt + "由" + src + "组成")) {
                    return true;
                }
            }
            case BELONGS_TO -> {
                if (s.contains(tgt + "属于" + src) || s.contains(src + "包含" + tgt)) {
                    return false;
                }
                if (s.contains(src + "属于" + tgt) || s.contains(src + "归属于" + tgt)) {
                    return true;
                }
            }
            case DEFINED_AS -> {
                if (s.contains(tgt + "是指" + src) || s.contains(tgt + "定义为" + src) || s.contains(tgt + "指的是" + src)) {
                    return false;
                }
                if (s.contains(src + "是指" + tgt) || s.contains(src + "指的是" + tgt) || s.contains(src + "定义为" + tgt)
                        || s.contains(src + "被定义为" + tgt) || s.contains(src + "即" + tgt)) {
                    return true;
                }
            }
            default -> {
                return true;
            }
        }
        // 没有能下定论的模式：默认接受
        return true;
    }
}
