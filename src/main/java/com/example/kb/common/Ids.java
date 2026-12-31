package com.example.kb.common;

import java.util.UUID;
import java.util.regex.Pattern;

public final class Ids {

    private static final Pattern SAFE_ID = Pattern.compile("^[a-zA-Z0-9_]{1,128}$");

    private Ids() {
    }

    /** 不带连字符的 UUID 字符串：保证 {kb_id}_{snapshot_id} 能直接当不加引号的 SQL 标识符用。 */
    public static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public static boolean isSafeId(String id) {
        return id != null && SAFE_ID.matcher(id).matches();
    }
}
