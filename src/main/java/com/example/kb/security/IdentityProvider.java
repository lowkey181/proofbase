package com.example.kb.security;

import com.example.kb.common.Actor;
import jakarta.servlet.http.HttpServletRequest;

/** E-10：解析请求身份。默认实现读取 X-User-Id 和 X-Roles 头。 */
public interface IdentityProvider {

    Actor resolve(HttpServletRequest request);
}
