package com.asset.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 登录态 Cookie 的统一出入口。
 *
 * <p>路由迁移（v5.110）：token 从前端 JS 可读的 sessionStorage 迁到 httpOnly Cookie，
 * JS 再拿不到凭证，XSS 无法窃取。响应体里仍保留 token 字段（见 LoginResponse），
 * 供 E2E 脚本用 Bearer 方式调用——过滤器同时认 Cookie 和 Header（见 JwtAuthenticationFilter）。
 *
 * <p>属性：
 * <ul>
 *   <li>httpOnly：JS 读不到，防 XSS 窃取；</li>
 *   <li>sameSite=Lax：跨站 POST 不带 Cookie，挡大部分 CSRF；</li>
 *   <li>secure：生产 HTTPS 必须开，本地 dev 关；由 {@code app.auth-cookie.secure} 控制；</li>
 *   <li>path=/、maxAge 与 JWT 有效期一致。</li>
 * </ul>
 */
@Component
public class AuthCookie {

    /** Cookie 名，前后端共用这一处定义（前端靠浏览器自动携带，不需知道名字以外的细节） */
    public static final String NAME = "asset_token";

    private final boolean secure;
    private final String sameSite;
    private final long maxAgeMinutes;

    public AuthCookie(
            @Value("${app.auth-cookie.secure:false}") boolean secure,
            @Value("${app.auth-cookie.same-site:Lax}") String sameSite,
            @Value("${app.jwt.expire-minutes:720}") long maxAgeMinutes) {
        this.secure = secure;
        this.sameSite = sameSite;
        this.maxAgeMinutes = maxAgeMinutes;
    }

    /** 登录 / 注册成功后写 Cookie */
    public void write(HttpServletResponse response, String token) {
        ResponseCookie cookie = ResponseCookie.from(NAME, token)
                .httpOnly(true)
                .secure(secure)
                .sameSite(sameSite)
                .path("/")
                .maxAge(Duration.ofMinutes(maxAgeMinutes))
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    /** 退出登录：用同名同属性的 Cookie 覆盖，Max-Age=0 让浏览器立刻删除 */
    public void clear(HttpServletResponse response) {
        ResponseCookie cookie = ResponseCookie.from(NAME, "")
                .httpOnly(true)
                .secure(secure)
                .sameSite(sameSite)
                .path("/")
                .maxAge(0)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    /** 从请求里读 Cookie；没有就返回 null */
    public static String read(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        for (Cookie cookie : cookies) {
            if (NAME.equals(cookie.getName())) {
                String value = cookie.getValue();
                return value == null || value.isBlank() ? null : value;
            }
        }
        return null;
    }
}
