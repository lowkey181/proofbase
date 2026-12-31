package com.example.kb.index.lexical;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.kb.common.Json;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EsLexicalIndexTest {

    @Test
    @SuppressWarnings("unchecked")
    void searchBodyUsesSeparateShouldClauses() {
        Map<String, Object> body = EsLexicalIndex.buildSearchBody(
                "MySQL 的事务隔离级别", List.of("USER:alice"), Map.of("docId", "doc-1"), 5);

        // 走一遍 JSON 往返，检查实际发给 Elasticsearch 的内容
        Map<String, Object> parsed = Json.toMap(Json.toJson(body));
        Map<String, Object> query = (Map<String, Object>) parsed.get("query");
        Map<String, Object> bool = (Map<String, Object>) query.get("bool");
        List<Object> must = (List<Object>) bool.get("must");
        assertThat(must).hasSize(1);
        Map<String, Object> innerBool = (Map<String, Object>) ((Map<String, Object>) must.get(0)).get("bool");
        Object should = innerBool.get("should");
        // 必须是包含两个单 key 子句的 JSON 数组，不能是同时放两个 key 的一个对象
        assertThat(should).isInstanceOf(List.class);
        List<Object> clauses = (List<Object>) should;
        assertThat(clauses).hasSize(2);
        assertThat((Map<String, Object>) clauses.get(0)).containsOnlyKeys("match_phrase");
        assertThat((Map<String, Object>) clauses.get(1)).containsOnlyKeys("match");
        assertThat(innerBool.get("minimum_should_match")).isEqualTo(1);

        List<Object> filter = (List<Object>) bool.get("filter");
        assertThat(filter).hasSize(2);
        assertThat(Json.toJson(filter.get(0))).contains("acl_principals").contains("USER:alice");
        assertThat(Json.toJson(filter.get(1))).contains("doc-1");
    }
}
