package com.example.kb.security;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * I-05 / H-04：所有过滤值都在进入存储前收窄为 String、Number 或 Boolean。
 * 列表、Map、数组、嵌套 JSON 以及带操作符字符的字符串一律拒绝。
 */
@Component
public class FilterValueCoercer {

    public static final Set<String> ALLOWED_KEYS = Set.of(
            "kbId", "docId", "docIds", "version", "tags", "updatedAfter", "updatedBefore", "strategyVersion", "fileName");

    private static final Pattern FORBIDDEN_CHARS = Pattern.compile("[\\u0000-\\u001f\\u007f$`{}\\[\\]()<>\"'\\\\;|&~!*=?%^,]");
    private static final Pattern OPERATOR_WORDS = Pattern.compile("(?i)(\\$|\\b(and|or|not|where|select|union|drop|delete|insert|update)\\b)");

    public Map<String, Object> coerceFilters(Map<String, Object> raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (raw == null) {
            return out;
        }
        for (Map.Entry<String, Object> e : raw.entrySet()) {
            String key = e.getKey();
            if (key == null || !ALLOWED_KEYS.contains(key)) {
                throw invalid("不支持的过滤字段: " + key);
            }
            out.put(key, coerceValue(key, e.getValue()));
        }
        return out;
    }

    public Object coerceValue(Object value) {
        return coerceValue("value", value);
    }

    private Object coerceValue(String key, Object value) {
        if (value == null) {
            throw invalid("过滤值不能为空: " + key);
        }
        if (value instanceof Collection<?> || value instanceof Map<?, ?> || value.getClass().isArray()) {
            throw invalid("过滤值不允许嵌套结构: " + key);
        }
        if (value instanceof String s) {
            return coerceString(key, s);
        }
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof Number n) {
            if (n instanceof Double d && (d.isNaN() || d.isInfinite())) {
                throw invalid("数值不合法: " + key);
            }
            if (n instanceof Float f && (f.isNaN() || f.isInfinite())) {
                throw invalid("数值不合法: " + key);
            }
            return n;
        }
        throw invalid("过滤值类型不合法: " + key + " (" + value.getClass().getSimpleName() + ")");
    }

    private String coerceString(String key, String s) {
        if (s.length() > 256) {
            throw invalid("过滤值过长: " + key);
        }
        if (FORBIDDEN_CHARS.matcher(s).find()) {
            throw invalid("过滤值包含非法字符: " + key);
        }
        if (s.contains("..")) {
            throw invalid("过滤值包含非法路径片段: " + key);
        }
        String trimmed = s.trim();
        // 上面已经拒绝了 "$" 开头和带操作符字符的值；嵌套 JSON 字符串里同样会出现 { } $ 等字符
        if (trimmed.startsWith("$")) {
            throw invalid("过滤值包含操作符: " + key);
        }
        if (trimmed.isEmpty()) {
            throw invalid("过滤值不能为空: " + key);
        }
        return trimmed;
    }

    public List<Object> coerceScalarList(List<?> values) {
        List<Object> out = new ArrayList<>();
        if (values == null) {
            return out;
        }
        for (Object v : values) {
            out.add(coerceValue(v));
        }
        return out;
    }

    private KbException invalid(String msg) {
        return new KbException(ErrorCode.RETRIEVAL_FILTER_INVALID, msg);
    }

    public static String digest(Map<String, Object> coerced) {
        if (coerced == null || coerced.isEmpty()) {
            return "nofilter";
        }
        StringBuilder sb = new StringBuilder();
        coerced.keySet().stream().sorted().forEach(k -> sb.append(k).append('=').append(coerced.get(k)).append(';'));
        return com.example.kb.common.Hashing.shortHash(sb.toString());
    }

    /** 召回后的过滤条件复检（给没有把所有过滤都下推的存储兜底）。 */
    public static boolean matches(DocumentRecord doc, Chunk chunk, Map<String, Object> filters) {
        if (filters == null || filters.isEmpty()) {
            return true;
        }
        if (doc == null || chunk == null) {
            return false;
        }
        if (filters.get("kbId") != null && !String.valueOf(filters.get("kbId")).equals(doc.kbId())) {
            return false;
        }
        if (filters.get("docId") != null && !String.valueOf(filters.get("docId")).equals(doc.id())) {
            return false;
        }
        if (filters.get("docIds") != null) {
            boolean hit = false;
            Object raw = filters.get("docIds");
            if (raw instanceof Collection<?> col) {
                for (Object o : col) {
                    if (doc.id().equals(String.valueOf(o))) {
                        hit = true;
                        break;
                    }
                }
            } else {
                for (String part : String.valueOf(raw).split("[,|\\s]+")) {
                    if (doc.id().equals(part.trim())) {
                        hit = true;
                        break;
                    }
                }
            }
            if (!hit) {
                return false;
            }
        }
        if (filters.get("version") != null) {
            int v = filters.get("version") instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(filters.get("version")));
            if (chunk.docVersion() != v) {
                return false;
            }
        }
        if (filters.get("strategyVersion") != null && !String.valueOf(filters.get("strategyVersion")).equals(chunk.strategyVersion())) {
            return false;
        }
        if (filters.get("tags") != null) {
            String tag = String.valueOf(filters.get("tags"));
            if (doc.tags() == null || !doc.tags().contains(tag)) {
                return false;
            }
        }
        if (filters.get("fileName") != null && (doc.sourceName() == null
                || !doc.sourceName().equalsIgnoreCase(String.valueOf(filters.get("fileName"))))) {
            return false;
        }
        if (filters.get("updatedAfter") != null) {
            java.time.Instant threshold = parseInstant(filters.get("updatedAfter"));
            if (doc.updatedAt() == null || doc.updatedAt().isBefore(threshold)) {
                return false;
            }
        }
        if (filters.get("updatedBefore") != null) {
            java.time.Instant threshold = parseInstant(filters.get("updatedBefore"));
            if (doc.updatedAt() == null || doc.updatedAt().isAfter(threshold)) {
                return false;
            }
        }
        return true;
    }

    private static java.time.Instant parseInstant(Object value) {
        if (value instanceof Number n) {
            return java.time.Instant.ofEpochMilli(n.longValue());
        }
        return java.time.Instant.parse(String.valueOf(value));
    }

    public static boolean isScalar(Object v) {
        return v instanceof String || v instanceof Number || v instanceof Boolean;
    }

    @SuppressWarnings("unused")
    private static boolean isNested(Object v) {
        return v instanceof Collection<?> || v instanceof Map<?, ?> || (v != null && v.getClass().isArray())
                || (v != null && v.getClass().isArray() && Array.getLength(v) > 0) || v instanceof BigDecimal;
    }
}
