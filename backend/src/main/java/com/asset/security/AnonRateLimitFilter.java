package com.asset.security;

import com.asset.common.cache.CacheStore;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.Set;

/**
 * 匿名接口 IP 频控。
 *
 * <p>登录接口已有 {@code LoginThrottleService} 按失败次数限流，但注册、验证码、
 * 两个查重接口、申诉与离线恢复都是匿名可访问的，之前完全没有频控——
 * 换个脚本就能批量枚举用户名/手机号、刷图形验证码、撞恢复码。
 *
 * <p>按「IP + 路径」每分钟计数，超阈值直接 429；窗口是自然分钟（够用且无状态）。
 * 计数走 {@link CacheStore}：`app.cache.mode=redis` 时多实例共享同一份额度，
 * 否则每台机器各算一份，等于把限额乘以机器数。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
public class AnonRateLimitFilter extends OncePerRequestFilter {

    private static final Set<String> GUARDED = Set.of(
            "/api/auth/register",
            "/api/auth/captcha",
            "/api/auth/captcha/verify",
            "/api/auth/username-available",
            "/api/auth/phone-available",
            "/api/auth/invite-code",
            "/api/auth/unban-request",
            "/api/auth/recover-system",
            "/api/auth/account-profiles",
            // 匿名接口一律限流：短信发送更是直接花钱的口子，不限流就是替别人交话费
            "/api/auth/sms/channel",
            "/api/auth/sms/send",
            "/api/auth/sms/verify",
            // 忘记密码三步都按 IP 限流：否则可以拿它当账号/手机号的探测接口刷
            "/api/auth/password-reset/request",
            "/api/auth/password-reset/status",
            "/api/auth/password-reset/confirm",
            // 短信自助重置三步：发码接口直接花钱，验码接口能被撞，都要限
            "/api/auth/password-reset/sms/send",
            "/api/auth/password-reset/sms/verify",
            "/api/auth/password-reset/sms/confirm");

    private static final Duration WINDOW = Duration.ofMinutes(1);

    private final CacheStore cacheStore;
    private final int limitPerMinute;

    public AnonRateLimitFilter(
            CacheStore cacheStore,
            @Value("${app.security.anon-rate-limit-per-minute:60}") int limitPerMinute) {
        this.cacheStore = cacheStore;
        this.limitPerMinute = Math.max(1, limitPerMinute);
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain chain) throws ServletException, IOException {
        String uri = request.getRequestURI();
        if (!GUARDED.contains(uri)) {
            chain.doFilter(request, response);
            return;
        }
        // 计数窗口由实现层保证原子（内存版 compute / Redis 版 INCR）
        long count = cacheStore.increment("rate:" + clientIp(request) + "|" + uri, WINDOW);
        if (count > limitPerMinute) {
            // Servlet 6.0 的 HttpServletResponse 还没有 SC_TOO_MANY_REQUESTS 常量
            response.setStatus(429);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(
                    "{\"code\":429,\"message\":\"请求过于频繁，请稍后再试\",\"data\":null}");
            return;
        }
        chain.doFilter(request, response);
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
