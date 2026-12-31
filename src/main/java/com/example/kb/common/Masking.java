package com.example.kb.common;

import java.util.regex.Pattern;

/**
 * 在密钥（sk- 开头的 key、Authorization 头、password/token/secret 字段）进入日志、trace 或审计前做脱敏（S-05）。
 */
public final class Masking {

    private static final Pattern SK_KEY = Pattern.compile("sk-[A-Za-z0-9_\\-]{6,}");
    private static final Pattern BEARER = Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._\\-]{6,}");
    private static final Pattern AUTH_HEADER = Pattern.compile("(?i)(authorization\\s*[:=]\\s*)(\\S+)");
    private static final Pattern KV_SECRET = Pattern.compile("(?i)((?:password|passwd|secret|token|api[_-]?key)\\s*[:=]\\s*)([^\\s,;\"']+)");

    private Masking() {
    }

    public static String mask(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String out = SK_KEY.matcher(text).replaceAll("sk-***");
        out = BEARER.matcher(out).replaceAll("$1***");
        out = AUTH_HEADER.matcher(out).replaceAll("$1***");
        out = KV_SECRET.matcher(out).replaceAll("$1***");
        return out;
    }

    public static String maskValue(String key, Object value) {
        if (key == null) {
            return value == null ? null : mask(String.valueOf(value));
        }
        String lower = key.toLowerCase();
        if (lower.contains("password") || lower.contains("secret") || lower.contains("token")
                || lower.contains("apikey") || lower.contains("api_key") || lower.contains("authorization")) {
            return "***";
        }
        return value == null ? null : mask(String.valueOf(value));
    }
}
