package com.example.kb.retrieval;

import com.example.kb.common.TextUtil;
import com.example.kb.domain.Intent;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** R-01 查询预处理和意图分类（KEYWORD / SEMANTIC / RELATIONAL）。 */
@Component
public class QueryPreprocessor {

    private static final Pattern ERROR_CODE = Pattern.compile("\\b[A-Z][A-Z0-9]*[_-][A-Z0-9_]+\\b");
    private static final Pattern CODE_WITH_DIGITS = Pattern.compile("\\b[A-Z]{1,}[A-Z0-9-]*\\d[A-Z0-9-]*\\b");
    private static final Pattern LONG_NUMBER = Pattern.compile("\\b\\d{4,}\\b");
    private static final Pattern RELATION_WORDS = Pattern.compile("(关系|关联|依赖|属于|包含|组成|导致|引起|路径|上下游|影响|连接|归属|调用链|关系图|之间|拓扑|链路)");

    public record PreprocessResult(String originalQuery, String normalizedQuery, Intent intent, boolean codeLike) {
    }

    public PreprocessResult preprocess(String rawQuery) {
        String normalized = TextUtil.normalize(rawQuery);
        boolean codeLike = isCodeLike(normalized);
        Intent intent;
        if (codeLike) {
            intent = Intent.KEYWORD;
        } else if (RELATION_WORDS.matcher(normalized).find()) {
            intent = Intent.RELATIONAL;
        } else {
            intent = Intent.SEMANTIC;
        }
        return new PreprocessResult(rawQuery, normalized, intent, codeLike);
    }

    public boolean isCodeLike(String query) {
        if (query == null || query.isBlank()) {
            return false;
        }
        return ERROR_CODE.matcher(query).find() || CODE_WITH_DIGITS.matcher(query).find()
                || LONG_NUMBER.matcher(query).find();
    }
}
