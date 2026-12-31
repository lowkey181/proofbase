package com.example.kb.common;

import java.util.Set;

/**
 * 解析后的请求身份。操作人字段一律取自这里，绝不从请求体读取（E-10）。
 */
public record Actor(String userId, Set<String> roles) {

    public Actor {
        roles = roles == null ? Set.of() : Set.copyOf(roles);
    }

    public boolean authenticated() {
        return userId != null && !userId.isBlank();
    }

    public boolean hasRole(String role) {
        return roles.contains(role);
    }
}
