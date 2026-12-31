package com.example.kb.chunk;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.Hashing;
import com.example.kb.common.KbException;
import com.example.kb.domain.DocumentType;
import com.example.kb.domain.ParsedDocument;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** C-01 / C-02 / C-08 策略注册表、默认映射和 strategy_version 计算。 */
@Component
public class ChunkStrategyRegistry {

    public static final String VERSION_PREFIX = "v1";
    private final Map<String, ChunkStrategy> strategies;

    public ChunkStrategyRegistry(List<ChunkStrategy> list) {
        Map<String, ChunkStrategy> map = new LinkedHashMap<>();
        for (ChunkStrategy s : list) {
            map.put(s.name(), s);
        }
        this.strategies = Map.copyOf(map);
    }

    public ChunkStrategy get(String name) {
        ChunkStrategy s = strategies.get(name);
        if (s == null) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "未知切分策略: " + name);
        }
        return s;
    }

    public Set<String> names() {
        return strategies.keySet();
    }

    public String resolve(DocumentType type, String kbOverride, Map<String, Object> kbChunkConfig, ParsedDocument doc,
                          boolean parentChildEnabled) {
        if (parentChildEnabled) {
            return ParentChildStrategy.NAME;
        }
        Object configStrategy = kbChunkConfig == null ? null : kbChunkConfig.get("strategy");
        String configured = kbOverride != null && !kbOverride.isBlank() ? kbOverride
                : (configStrategy instanceof String s && !s.isBlank() ? s : null);
        if (configured != null) {
            if (!strategies.containsKey(configured)) {
                throw new KbException(ErrorCode.VALIDATION_FAILED, "未知切分策略: " + configured);
            }
            return configured;
        }
        if (type == DocumentType.EXCEL || type == DocumentType.CSV) {
            return RowRecordStrategy.NAME;
        }
        if (type == DocumentType.MARKDOWN) {
            if (looksLikeClauseDocument(doc)) {
                return StructuralClauseStrategy.NAME;
            }
            return RecursiveSectionStrategy.NAME;
        }
        return RecursiveSectionStrategy.NAME;
    }

    public static boolean looksLikeClauseDocument(ParsedDocument doc) {
        if (doc == null || doc.blocks() == null) {
            return false;
        }
        long clauseHeadings = doc.blocks().stream()
                .map(b -> b.sectionPath() == null ? "" : b.sectionPath())
                .distinct()
                .filter(p -> p.matches(".*第[一二三四五六七八九十百千0-9]+[章节条部分].*"))
                .count();
        return clauseHeadings >= 2;
    }

    /** strategy_version = name@v1-{hash(规范化参数)}；任一参数变化都会生成新版本（H-01）。 */
    public String versionOf(ChunkParams params) {
        return params.strategy() + "@" + VERSION_PREFIX + "-" + Hashing.shortHash(params.canonical());
    }
}
