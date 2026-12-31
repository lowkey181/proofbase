package com.example.kb.security;

import com.example.kb.common.Actor;
import com.example.kb.common.ApiResponse;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.Ids;
import com.example.kb.common.Json;
import com.example.kb.common.TraceContext;
import com.example.kb.config.KbProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 入口过滤器（E-06、E-10）：生成/透传 traceId 到 MDC 和响应头，解析操作人，
 * 并在进入 controller 之前用 401 拒绝未认证的 /api/** 请求。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdentityFilter extends OncePerRequestFilter {

    private final IdentityProvider identityProvider;
    private final com.example.kb.repository.CatalogRepository catalog;
    private final KbProperties props;

    public TraceIdentityFilter(IdentityProvider identityProvider, com.example.kb.repository.CatalogRepository catalog,
                               KbProperties props) {
        this.identityProvider = identityProvider;
        this.catalog = catalog;
        this.props = props;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // 绝不接受客户端传来的 trace id：它是 query_log 的主键，必须由服务端生成，
        // 防止覆盖其他调用方的 trace/答案记录。
        String traceId = TraceContext.newTraceId();
        TraceContext.setTraceId(traceId);
        MDC.put("traceId", traceId);
        response.setHeader("X-Trace-Id", traceId);
        try {
            Actor actor = identityProvider.resolve(request);
            if (actor.authenticated() && actor.roles().isEmpty()) {
                actor = new Actor(actor.userId(), new java.util.LinkedHashSet<>(catalog.rolesOf(actor.userId())));
            }
            TraceContext.setActor(actor);
            String path = request.getRequestURI();
            boolean api = path != null && path.startsWith("/api/");
            boolean preflight = "OPTIONS".equalsIgnoreCase(request.getMethod());
            boolean publicAuth = "/api/auth/login".equals(path);
            if (api && !preflight && !publicAuth && !actor.authenticated()) {
                writeError(response, HttpServletResponse.SC_UNAUTHORIZED, ErrorCode.AUTH_UNAUTHENTICATED);
                return;
            }
            if (!preflight && path != null && path.startsWith("/actuator")
                    && !path.equals("/actuator/health") && !path.startsWith("/actuator/health/")) {
                // Actuator 指标会暴露内部延迟/费用/模型数据：只允许配置的抓取 token
                // 或拥有 ops:read 的调用方，绝不开放匿名访问。
                if (validMetricsToken(request) || (actor.authenticated() && Authz.has(actor, "ops:read"))) {
                    chain.doFilter(request, response);
                } else if (!actor.authenticated()) {
                    writeError(response, HttpServletResponse.SC_UNAUTHORIZED, ErrorCode.AUTH_UNAUTHENTICATED);
                } else {
                    writeError(response, HttpServletResponse.SC_FORBIDDEN, ErrorCode.AUTH_FORBIDDEN);
                }
                return;
            }
            chain.doFilter(request, response);
        } finally {
            TraceContext.clear();
            MDC.remove("traceId");
        }
    }

    private boolean validMetricsToken(HttpServletRequest request) {
        String configured = props.getSecurity() == null ? null : props.getSecurity().getMetricsToken();
        if (configured == null || configured.isBlank()) {
            return false;
        }
        String supplied = request.getHeader("X-Metrics-Token");
        return supplied != null && MessageDigest.isEqual(configured.getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeError(HttpServletResponse response, int status, ErrorCode code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        String body = Json.toJson(ApiResponse.fail(code, code.defaultMessage()));
        response.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }

    static boolean safeTrace(String traceId) {
        return Ids.isSafeId(traceId);
    }
}
