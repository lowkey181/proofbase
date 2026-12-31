package com.example.kb.security;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import java.util.Locale;

/**
 * 细粒度的能力项检查，供不针对单个知识库的运维接口（运维控制台、指标、审计）使用。
 * 资源级访问仍由 {@link AclService} 强制校验。
 */
public final class Authz {

    private Authz() {
    }

    public static boolean has(Actor actor, String capability) {
        return actor != null && actor.authenticated() && Capabilities.of(actor).contains(capability);
    }

    public static boolean isAdmin(Actor actor) {
        if (actor == null || actor.roles() == null) {
            return false;
        }
        for (String role : actor.roles()) {
            String lower = role == null ? "" : role.toLowerCase(Locale.ROOT);
            if (lower.equals("admin") || lower.equals("administrator")) {
                return true;
            }
        }
        return false;
    }

    public static void require(Actor actor, String capability) {
        if (!has(actor, capability)) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN, "缺少操作权限: " + capability);
        }
    }

    public static void requireAdmin(Actor actor) {
        if (!isAdmin(actor)) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN, "需要管理员权限");
        }
    }
}
