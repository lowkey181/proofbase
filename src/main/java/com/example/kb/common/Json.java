package com.example.kb.common;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

public final class Json {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private Json() {
    }

    public static JsonMapper mapper() {
        return MAPPER;
    }

    public static String toJson(Object value) {
        if (value == null) {
            return null;
        }
        return MAPPER.writeValueAsString(value);
    }

    public static <T> T fromJson(String json, Class<T> type) {
        if (json == null || json.isBlank()) {
            return null;
        }
        return MAPPER.readValue(json, type);
    }

    public static <T> T fromJson(String json, TypeReference<T> type) {
        if (json == null || json.isBlank()) {
            return null;
        }
        return MAPPER.readValue(json, type);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> toMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        return MAPPER.readValue(json, Map.class);
    }

    public static List<Object> toList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        return MAPPER.readValue(json, new TypeReference<List<Object>>() {
        });
    }

    public static <T> List<T> toList(String json, Class<T> type) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        List<Object> raw = toList(json);
        List<T> out = new ArrayList<>();
        for (Object o : raw) {
            out.add(MAPPER.convertValue(o, type));
        }
        return out;
    }

    public static String[] toStringArray(String json) {
        if (json == null || json.isBlank()) {
            return new String[0];
        }
        List<Object> raw = toList(json);
        String[] arr = new String[raw.size()];
        for (int i = 0; i < raw.size(); i++) {
            arr[i] = String.valueOf(raw.get(i));
        }
        return arr;
    }

    public static List<String> toStringList(String json) {
        return new ArrayList<>(List.of(toStringArray(json)));
    }

    public static <T> T convert(Object value, Class<T> type) {
        if (value == null) {
            return null;
        }
        return MAPPER.convertValue(value, type);
    }

    public static Map<String, Object> asMap(Object value) {
        if (value == null) {
            return Map.of();
        }
        if (value instanceof Map<?, ?> m) {
            @SuppressWarnings("unchecked")
            Map<String, Object> cast = (Map<String, Object>) m;
            return cast;
        }
        return MAPPER.convertValue(value, new TypeReference<Map<String, Object>>() {
        });
    }

    public static String toJsonOrNull(Collection<?> values) {
        return values == null ? null : toJson(values);
    }
}
