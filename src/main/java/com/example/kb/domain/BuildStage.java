package com.example.kb.domain;

public enum BuildStage {
    PARSE, CHUNK, EMBED, INDEX, GRAPH, EVAL;

    public static BuildStage parse(String value) {
        if (value == null) {
            return null;
        }
        try {
            return BuildStage.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public BuildStage next() {
        int i = ordinal() + 1;
        return i < values().length ? values()[i] : null;
    }
}
