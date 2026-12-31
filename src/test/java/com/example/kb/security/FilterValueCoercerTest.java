package com.example.kb.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** I-05：过滤值收窄为标量；嵌套结构和操作符字符会被拒绝。 */
class FilterValueCoercerTest {

    private final FilterValueCoercer coercer = new FilterValueCoercer();

    @Test
    void acceptsScalarValuesOfAllowedKeys() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("docId", "  doc-1  ");
        raw.put("version", 2);
        raw.put("updatedAfter", "2026-01-01T00:00:00Z");
        raw.put("tags", "finance");
        Map<String, Object> coerced = coercer.coerceFilters(raw);
        assertThat(coerced).containsEntry("docId", "doc-1").containsEntry("version", 2)
                .containsEntry("updatedAfter", "2026-01-01T00:00:00Z").containsEntry("tags", "finance");
    }

    @Test
    void rejectsUnknownKeysAndNullValues() {
        assertInvalid(() -> coercer.coerceFilters(Map.of("unknownKey", "x")));
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("docId", null);
        assertInvalid(() -> coercer.coerceFilters(raw));
    }

    @Test
    void rejectsNestedStructuresAndArrays() {
        assertInvalid(() -> coercer.coerceFilters(Map.of("tags", List.of("a", "b"))));
        assertInvalid(() -> coercer.coerceFilters(Map.of("docId", Map.of("$gt", ""))));
        assertInvalid(() -> coercer.coerceValue(new String[]{"a"}));
        assertInvalid(() -> coercer.coerceValue(new Object()));
    }

    @Test
    void rejectsOperatorCharactersAndNestedJsonBypass() {
        assertInvalid(() -> coercer.coerceFilters(Map.of("docId", "$where")));
        assertInvalid(() -> coercer.coerceFilters(Map.of("docId", "{\"$gt\": 1}")));
        assertInvalid(() -> coercer.coerceFilters(Map.of("docId", "a' OR 1=1 --")));
        assertInvalid(() -> coercer.coerceFilters(Map.of("docId", "x; drop table kb")));
        assertInvalid(() -> coercer.coerceFilters(Map.of("docId", "../../etc/passwd")));
        assertInvalid(() -> coercer.coerceValue("a\nb"));
    }

    @Test
    void digestIsStableAndSensitiveToValues() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("docId", "d1");
        a.put("version", 1);
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("version", 1);
        b.put("docId", "d1");
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("docId", "d2");
        c.put("version", 1);
        assertThat(FilterValueCoercer.digest(a)).isEqualTo(FilterValueCoercer.digest(b));
        assertThat(FilterValueCoercer.digest(a)).isNotEqualTo(FilterValueCoercer.digest(c));
        assertThat(FilterValueCoercer.digest(Map.of())).isEqualTo(FilterValueCoercer.digest(null));
    }

    private static void assertInvalid(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(KbException.class)
                .extracting(e -> ((KbException) e).code())
                .isEqualTo(ErrorCode.RETRIEVAL_FILTER_INVALID);
    }
}
