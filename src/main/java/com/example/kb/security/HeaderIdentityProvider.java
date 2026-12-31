package com.example.kb.security;

import com.example.kb.common.Actor;
import com.example.kb.config.KbProperties;
import com.example.kb.repository.CatalogRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 从以下两种来源解析调用方身份：
 * 1) /api/auth/login 签发的不透明服务端会话 token（Authorization: Bearer ... 或 X-Session-Token）；
 * 2) 仅在显式配置了 kb.security.gateway-secret 时，信任网关头（X-User-Id + X-Gateway-Secret）。
 * 没有网关密钥时，客户端提供的 X-User-Id / X-Roles 一律不信任；角色在能查到用户表时一律取自 user_role。
 */
@Component
public class HeaderIdentityProvider implements IdentityProvider {

    private final KbProperties props;
    private final AuthService authService;
    private final CatalogRepository catalog;

    public HeaderIdentityProvider(KbProperties props, AuthService authService, CatalogRepository catalog) {
        this.props = props;
        this.authService = authService;
        this.catalog = catalog;
    }

    @Override
    public Actor resolve(HttpServletRequest request) {
        String token = AuthService.bearerToken(request.getHeader("Authorization"), request.getHeader("X-Session-Token"));
        if (token != null) {
            return authService.resolveToken(token);
        }
        String configured = props.getSecurity() == null ? null : props.getSecurity().getGatewaySecret();
        if (configured == null || configured.isBlank()) {
            return new Actor(null, Set.of());
        }
        String supplied = request.getHeader("X-Gateway-Secret");
        if (supplied == null || !MessageDigest.isEqual(
                configured.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8))) {
            return new Actor(null, Set.of());
        }
        String userId = request.getHeader("X-User-Id");
        if (userId == null || userId.isBlank()) {
            return new Actor(null, Set.of());
        }
        userId = userId.trim();
        if (userId.length() > 128) {
            userId = userId.substring(0, 128);
        }
        Set<String> roles = new LinkedHashSet<>(catalog.rolesOf(userId));
        if (roles.isEmpty()) {
            String roleHeader = request.getHeader("X-Roles");
            if (roleHeader != null && !roleHeader.isBlank()) {
                Arrays.stream(roleHeader.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .forEach(roles::add);
            }
        }
        return new Actor(userId, roles);
    }
}
