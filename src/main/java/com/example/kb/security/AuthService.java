package com.example.kb.security;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.Ids;
import com.example.kb.common.KbException;
import com.example.kb.config.KbProperties;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.Db;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/**
 * 本地认证：PBKDF2 密码校验和不透明的服务端会话。角色一律取自 user_role 表，
 * 绝不信任客户端提供的头。信任网关模式由 HeaderIdentityProvider 处理。
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final int TOKEN_BYTES = 32;

    private final Db db;
    private final CatalogRepository catalog;
    private final PasswordHasher hasher;
    private final AuditService audit;
    private final KbProperties props;
    private final Environment environment;
    private final SecureRandom random = new SecureRandom();

    public AuthService(Db db, CatalogRepository catalog, PasswordHasher hasher, AuditService audit,
                       KbProperties props, Environment environment) {
        this.db = db;
        this.catalog = catalog;
        this.hasher = hasher;
        this.audit = audit;
        this.props = props;
        this.environment = environment;
    }

    public record LoginResult(String token, String userId, Set<String> roles, Instant expiresAt) {
    }

    public LoginResult login(String username, String password) {
        String user = username == null ? "" : username.trim();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("username", user.length() > 128 ? user.substring(0, 128) : user);
        if (user.isEmpty() || password == null || password.isEmpty() || user.length() > 128 || password.length() > 512) {
            audit.failure(null, "LOGIN", "invalid credentials", detail);
            throw new KbException(ErrorCode.AUTH_UNAUTHENTICATED, "用户名或密码错误");
        }
        Map<String, Object> cred = db.row("SELECT password_hash, salt, iterations FROM user_credential WHERE user_id = ?", user)
                .orElse(null);
        if (cred == null) {
            audit.failure(null, "LOGIN", "invalid credentials", detail);
            throw new KbException(ErrorCode.AUTH_UNAUTHENTICATED, "用户名或密码错误");
        }
        String status = db.row("SELECT status FROM app_user WHERE id = ?", user)
                .map(r -> String.valueOf(r.get("status"))).orElse("DISABLED");
        if (!"ACTIVE".equalsIgnoreCase(status)) {
            audit.failure(null, "LOGIN", "user disabled", detail);
            throw new KbException(ErrorCode.AUTH_UNAUTHENTICATED, "用户名或密码错误");
        }
        int iterations = cred.get("iterations") instanceof Number n ? n.intValue() : PasswordHasher.DEFAULT_ITERATIONS;
        boolean ok = hasher.matches(password, String.valueOf(cred.get("password_hash")),
                String.valueOf(cred.get("salt")), iterations);
        if (!ok) {
            audit.failure(null, "LOGIN", "invalid credentials", detail);
            throw new KbException(ErrorCode.AUTH_UNAUTHENTICATED, "用户名或密码错误");
        }
        Set<String> roles = new LinkedHashSet<>(catalog.rolesOf(user));
        String token = newToken();
        Instant now = Instant.now();
        Duration ttl = props.getSecurity() == null || props.getSecurity().getSessionTtl() == null
                ? Duration.ofHours(8) : props.getSecurity().getSessionTtl();
        Instant expiresAt = now.plus(ttl);
        db.update("INSERT INTO user_session (token_hash, user_id, expires_at, created_at, last_used_at) VALUES (?, ?, ?, ?, ?)",
                hashToken(token), user, Db.ts(expiresAt), Db.ts(now), Db.ts(now));
        audit.success(null, "LOGIN", detail);
        return new LoginResult(token, user, roles, expiresAt);
    }

    /** 把不透明会话 token 解析为 Actor；无效或过期时返回未认证的 Actor。 */
    public Actor resolveToken(String token) {
        if (token == null || token.isBlank() || token.length() > 512) {
            return new Actor(null, Set.of());
        }
        String hash = hashToken(token);
        Map<String, Object> row = db.row(
                "SELECT s.user_id, s.expires_at, s.revoked_at, u.status FROM user_session s LEFT JOIN app_user u ON u.id = s.user_id WHERE s.token_hash = ?",
                hash).orElse(null);
        if (row == null) {
            return new Actor(null, Set.of());
        }
        Instant expiresAt = row.get("expires_at") instanceof java.sql.Timestamp ts ? ts.toInstant() : null;
        if (expiresAt == null || !expiresAt.isAfter(Instant.now()) || row.get("revoked_at") != null) {
            return new Actor(null, Set.of());
        }
        if (!"ACTIVE".equalsIgnoreCase(String.valueOf(row.get("status")))) {
            return new Actor(null, Set.of());
        }
        String userId = String.valueOf(row.get("user_id"));
        db.update("UPDATE user_session SET last_used_at = now() WHERE token_hash = ?", hash);
        return new Actor(userId, new LinkedHashSet<>(catalog.rolesOf(userId)));
    }

    public void logout(String token) {
        if (token == null || token.isBlank()) {
            return;
        }
        db.update("UPDATE user_session SET revoked_at = now() WHERE token_hash = ? AND revoked_at IS NULL", hashToken(token));
    }

    public void setPassword(String userId, String password) {
        if (userId == null || userId.isBlank() || password == null || password.length() < 8) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "密码至少 8 位");
        }
        catalog.ensureUser(userId, userId);
        PasswordHasher.HashedPassword hashed = hasher.hash(password);
        db.update("INSERT INTO user_credential (user_id, password_hash, salt, iterations, updated_at) VALUES (?, ?, ?, ?, now()) "
                        + "ON CONFLICT (user_id) DO UPDATE SET password_hash = EXCLUDED.password_hash, salt = EXCLUDED.salt, "
                        + "iterations = EXCLUDED.iterations, updated_at = now()",
                userId, hashed.hash(), hashed.salt(), hashed.iterations());
    }

    public void ensureRole(String userId, String role) {
        catalog.ensureUser(userId, userId);
        db.update("INSERT INTO user_role (user_id, role_id) VALUES (?, ?) ON CONFLICT (user_id, role_id) DO NOTHING",
                userId, role);
    }

    /**
     * 生产初始化显式通过环境变量完成：
     * KB_ADMIN_USER / KB_ADMIN_PASSWORD 创建或更新管理员凭据；
     * KB_DEMO_PASSWORD 仅用于本地/演示环境，给种子演示用户设置密码。
     * 不附带任何默认凭据。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void bootstrapFromEnvironment() {
        try {
            String adminUser = environment.getProperty("KB_ADMIN_USER", "").trim();
            String adminPassword = environment.getProperty("KB_ADMIN_PASSWORD", "");
            if (!adminUser.isEmpty() && !adminPassword.isEmpty()) {
                setPassword(adminUser, adminPassword);
                ensureRole(adminUser, "admin");
                log.info("bootstrap admin credential configured for user={}", adminUser);
            }
            String demoPassword = environment.getProperty("KB_DEMO_PASSWORD", "");
            if (!demoPassword.isEmpty()) {
                for (String user : new String[]{"alice", "bob", "carol"}) {
                    setPassword(user, demoPassword);
                }
                log.warn("KB_DEMO_PASSWORD is set: demo users alice/bob/carol have local passwords; disable in production");
            }
            long credentials = db.count("SELECT COUNT(*) FROM user_credential");
            if (credentials == 0 && adminPassword.isEmpty() && demoPassword.isEmpty()) {
                log.warn("no local credentials configured: configure KB_ADMIN_USER/KB_ADMIN_PASSWORD or use a trusted gateway");
            }
        } catch (Exception e) {
            log.warn("auth bootstrap skipped: {}", e.getMessage());
        }
    }

    public String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String hashToken(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String bearerToken(String authorizationHeader, String sessionHeader) {
        if (authorizationHeader != null && authorizationHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String token = authorizationHeader.substring(7).trim();
            if (!token.isEmpty()) {
                return token;
            }
        }
        if (sessionHeader != null && !sessionHeader.isBlank()) {
            return sessionHeader.trim();
        }
        return null;
    }

    public static String newUserId() {
        return Ids.newId();
    }
}
