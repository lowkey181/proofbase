package com.example.kb.api;

import com.example.kb.common.Actor;
import com.example.kb.common.ApiResponse;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.common.TraceContext;
import com.example.kb.security.AuthService;
import com.example.kb.security.Capabilities;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 会话接口：本地密码登录签发不透明会话 token，登出时吊销。 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    public record LoginRequest(String username, String password) {
    }

    @GetMapping("/me")
    public ApiResponse<Map<String, Object>> me() {
        return ApiResponse.ok(view(TraceContext.requireActor()));
    }

    @PostMapping("/login")
    public ApiResponse<Map<String, Object>> login(@RequestBody(required = false) LoginRequest req) {
        if (req == null) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "username 和 password 不能为空");
        }
        AuthService.LoginResult result = authService.login(req.username(), req.password());
        Actor actor = new Actor(result.userId(), result.roles());
        Map<String, Object> out = view(actor);
        out.put("token", result.token());
        out.put("expiresAt", result.expiresAt());
        return ApiResponse.ok(out);
    }

    @PostMapping("/logout")
    public ApiResponse<Map<String, Object>> logout(HttpServletRequest request) {
        String token = AuthService.bearerToken(request.getHeader("Authorization"), request.getHeader("X-Session-Token"));
        authService.logout(token);
        return ApiResponse.ok(Map.of("loggedOut", true));
    }

    private static Map<String, Object> view(Actor actor) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("userId", actor.userId());
        out.put("roles", actor.roles());
        out.put("capabilities", Capabilities.of(actor));
        return out;
    }
}
