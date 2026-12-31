package com.example.kb.security;

import com.example.kb.common.Actor;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 本地能力项映射，只用于界面显隐；后端接口仍会对每个请求校验 ACL/角色。 */
public final class Capabilities {

    private static final List<String> ALL = List.of(
            "kb:read", "kb:write", "kb:admin", "document:write", "build:write", "deploy:write",
            "eval:read", "eval:write", "graph:read", "graph:write", "ops:read", "ops:write", "audit:read");

    private Capabilities() {
    }

    public static List<String> of(Actor actor) {
        if (actor == null) {
            return List.of();
        }
        Set<String> roles = actor.roles() == null ? Set.of() : actor.roles();
        List<String> lower = new ArrayList<>();
        for (String r : roles) {
            lower.add(r == null ? "" : r.toLowerCase(Locale.ROOT));
        }
        if (lower.contains("admin") || lower.contains("administrator")) {
            return ALL;
        }
        if (lower.contains("ops")) {
            return List.of("kb:read", "eval:read", "graph:read", "ops:read", "ops:write", "audit:read");
        }
        if (lower.contains("editor") || lower.contains("writer")) {
            return List.of("kb:read", "kb:write", "document:write", "build:write", "deploy:write",
                    "eval:read", "eval:write", "graph:read", "graph:write");
        }
        if (lower.contains("viewer") || lower.contains("reader")) {
            return List.of("kb:read", "eval:read", "graph:read");
        }
        // 已登录用户默认只有读权限；写/运维接口在服务端校验 ACL/角色。
        return List.of("kb:read", "eval:read", "graph:read");
    }
}
