package com.asset.security;

import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.service.AuthService;
import com.asset.module.session.service.AdminSessionService;
import com.asset.module.system.entity.SecurityPolicy;
import com.asset.module.system.service.SecurityPolicyService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JWT 鉴权过滤器。
 *
 * <p>顺序：解析 token → 按 accountId 查库 → 写 {@link AuthContext} 与 Spring Security 上下文。
 *
 * <p>三个容易踩的点：
 * <ul>
 *   <li>**必须查库**，不能只信 token 里的 role：封禁、注销、降级要立即生效；</li>
 *   <li>**必须 finally 清理** ThreadLocal 与 SecurityContext，否则线程复用会把上一个请求的
 *       身份带给下一个请求（最典型的越权事故原因）；</li>
 *   <li>**无效 token 不抛异常**，只当作未登录——否则访问公开接口时带一个过期 token
 *       也会 500，前端拿不到任何可用信息。</li>
 * </ul>
 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

    private final JwtTokenProvider tokenProvider;
    private final AuthService authService;
    private final SessionGuard sessionGuard;
    private final SecurityPolicyService policyService;
    private final ObjectMapper objectMapper;
    private final AdminSessionService sessionService;

    public JwtAuthenticationFilter(JwtTokenProvider tokenProvider,
                                   AuthService authService,
                                   SessionGuard sessionGuard,
                                   SecurityPolicyService policyService,
                                   ObjectMapper objectMapper,
                                   AdminSessionService sessionService) {
        this.tokenProvider = tokenProvider;
        this.authService = authService;
        this.sessionGuard = sessionGuard;
        this.policyService = policyService;
        this.objectMapper = objectMapper;
        this.sessionService = sessionService;
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain chain) throws ServletException, IOException {
        try {
            String token = resolveToken(request);
            JwtTokenProvider.TokenPayload payload = tokenProvider.parse(token);
            if (payload != null) {
                SysUser user = authService.findById(payload.accountId());
                // 已封禁 / 已注销的账号，即便 token 未过期也不再授予任何身份
                if (user != null && (user.getStatus() == null || user.getStatus() == 1)) {
                    if (tokenRevoked(user, payload)) {
                        // 版本不匹配（改密 / 封禁 / 重置密码）：顺手把会话台账标成失效
                        sessionService.revokeByToken(token, "TOKEN_VERSION");
                    } else if (isAdmin(user) && sessionService.isRevoked(token)) {
                        // 单会话吊销：这一台被踢了，别的设备仍然有效
                        reject(response, 401, "该登录已退出或已过期，请重新登录");
                        return;
                    } else {
                        // 会话与密码策略的执行点（策略本身在 sys_security_policy，页面可改）
                        SecurityPolicy policy = policyService.load();
                        if (isAdmin(user) && sessionGuard.idleExpired(user.getId(), policy)) {
                            reject(response, 401, "长时间未操作，登录状态已失效，请重新登录");
                            return;
                        }
                        if (isAdmin(user) && sessionGuard.passwordExpired(user, policy)
                                && !passwordRotationBypass(request)) {
                            reject(response, 403, "登录密码已超过 "
                                    + policy.getPasswordMaxAgeDays() + " 天未更换，请先修改密码");
                            return;
                        }
                        sessionGuard.touch(user.getId());
                        // 活跃时间落库节流 60 秒；列表里的「最后活跃」由此而来
                        sessionService.touch(token);

                        String ip = clientIp(request);
                        AdminPrincipal principal = authService.buildPrincipal(user, ip, request.getHeader("User-Agent"));
                        AuthContext.set(principal);
                        SecurityContextHolder.getContext().setAuthentication(
                                new UsernamePasswordAuthenticationToken(
                                        principal, null,
                                        List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole())))
                        );
                    }
                }
            }
            chain.doFilter(request, response);
        } finally {
            AuthContext.clear();
            SecurityContextHolder.clearContext();
        }
    }

    /**
     * 会话版本是否已被吊销（改密 / 重置密码 / 封禁 / 注销时库里的值 +1）。
     *
     * <p>对不上就不写身份，后续按未登录处理：受保护接口返回 401，前端会自动跳登录页。
     * 这里**不抛异常**——公开接口带一个旧 token 也不该 500。
     */
    private boolean tokenRevoked(SysUser user, JwtTokenProvider.TokenPayload payload) {
        int current = user.getTokenVersion() == null ? 0 : user.getTokenVersion();
        if (current == payload.tokenVersion()) return false;
        log.debug("账号 {} 的 token 已失效（签发版本 {}，当前 {}）",
                user.getUsername(), payload.tokenVersion(), current);
        return true;
    }

    private boolean isAdmin(SysUser user) {
        return "ADMIN".equals(user.getRole());
    }

    /**
     * 密码过期后仍然放行的请求。
     *
     * <p>只拦写操作：整站拦成 403 会让管理员连后台页面都打不开，
     * 也找不到「修改密码」入口——那样策略就从"强制轮换"变成了"账号锁死"。
     * 改密接口本身必须放行，否则过期之后永远改不了密码。
     */
    private boolean passwordRotationBypass(HttpServletRequest request) {
        String method = request.getMethod();
        if ("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)
                || "OPTIONS".equalsIgnoreCase(method)) {
            return true;
        }
        String uri = request.getRequestURI();
        return uri.endsWith("/my/password") || uri.startsWith("/api/auth/");
    }

    /** 直接写 401/403：这两类拒绝发生在身份写入之前，交给后面的 Security 只会变成一句泛化的 403 */
    private void reject(HttpServletResponse response, int status, String message) throws IOException {
        if (response.isCommitted()) return;
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", status);
        body.put("message", message);
        body.put("data", null);
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }

    private String resolveToken(HttpServletRequest request) {
        // 优先 httpOnly Cookie（浏览器自动携带，JS 读不到，XSS 无法窃取）；
        // 读不到再回退 Authorization Header（E2E 脚本与旧客户端走这条）。
        // 两条通道并存，保证迁移期任何时刻都能回退，且测试脚本无需改动。
        String fromCookie = AuthCookie.read(request);
        if (fromCookie != null) return fromCookie;
        String header = request.getHeader("Authorization");
        if (header == null) return null;
        String prefix = "Bearer ";
        return header.startsWith(prefix) ? header.substring(prefix.length()).trim() : header.trim();
    }

    /** 取真实来源 IP：反向代理后 remoteAddr 是网关地址，审计需要 X-Forwarded-For 首跳 */
    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
