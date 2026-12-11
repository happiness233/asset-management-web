package com.asset.security;

import com.asset.module.admin.service.DeniedAuditLogger;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;

/**
 * 服务端权限裁决（P0 / P1）。
 *
 * <p>四条铁律：
 * <ol>
 *   <li><b>身份只认 token</b>：{@link AuthContext} 由鉴权过滤器按 token 查会话表写入，
 *       业务接口不得从请求体 / Query 读取 role、adminRole、permissions；</li>
 *   <li><b>职责分离</b>：SYSTEM 默认只做账号治理、全局配置与审计，业务模块（审核/资产/线索/法拍/委托）
 *       一律拒绝，即便它拥有全部权限点；</li>
 *   <li><b>治理模式 / 管理模式</b>：SYSTEM 可通过 {@code X-Admin-Mode: MANAGEMENT}
 *       显式切到管理模式，此时业务写操作放行——但**默认必须是治理模式**（不带头一律按治理判定，
 *       失败闭合），且只在 SYSTEM 身上生效，不要指望普通运营能用它提权；</li>
 *   <li><b>默认拒绝</b>：没有 {@link RequirePermission} 的写接口也必须登录；
 *       声明了权限的接口，权限不足 / 临时授权过期 / 只读账号写操作一律 403。</li>
 * </ol>
 *
 * <p>注意：本类只做裁决，不负责解析 token。接入 JWT 时在
 * {@code JwtAuthenticationFilter} 中解析 token → 查会话表 → {@code AuthContext.set(principal)}，
 * 并在 finally 中 {@code AuthContext.clear()}。
 */
public class AdminPermissionInterceptor implements HandlerInterceptor {

    private final DeniedAuditLogger deniedAudit;

    public AdminPermissionInterceptor(DeniedAuditLogger deniedAudit) {
        this.deniedAudit = deniedAudit;
    }

    /** 治理模式下的合法模块：账号治理（用户 / 企业 / 管理员）+ 邀请码 + 审计 + 功能开关 */
    private static final String GOVERNANCE_PERMISSIONS = "ADMIN,LOG,INVITE,USER,ENTERPRISE,FEATURE";

    /** 前端切换管理模式时带上的请求头；值必须等于 MANAGEMENT */
    public static final String MODE_HEADER = "X-Admin-Mode";
    public static final String MODE_MANAGEMENT = "MANAGEMENT";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if (!(handler instanceof HandlerMethod method)) {
            return true;
        }
        RequirePermission required = method.getMethodAnnotation(RequirePermission.class);
        if (required == null) {
            required = method.getBeanType().getAnnotation(RequirePermission.class);
        }
        if (required == null) {
            return true;
        }

        AdminPrincipal principal = AuthContext.get();
        if (principal == null) {
            return reject(response, 401, "登录状态已失效，请重新登录");
        }

        AdminPermission need = required.value();
        String action = required.action().isBlank() ? need.label() : required.action();

        // 职责分离：SYSTEM 在治理模式下不得执行业务写操作
        if (principal.isSystem() && required.write() && !isGovernance(need)
                && !isManagementMode(request)) {
            return reject(response, 403,
                    "当前为治理模式：系统管理员只做账号治理与审计，" + action
                            + "请切换到管理模式或由超级管理员执行");
        }

        if (!holdsAny(principal, needed(required))) {
            return reject(response, 403,
                    "当前账号未开通「" + need.label() + "」权限，无法" + action);
        }
        if (required.write() && principal.readOnly()) {
            String reason = "当前账号为只读权限，不能执行该操作";
            deniedAudit.deny(principal, request, required.value().name(), need.label(), action, reason);
            return reject(response, 403, reason);
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        AuthContext.clear();
    }

    /** 管理模式只对 SYSTEM 生效；普通运营带这个头没有意义（他们的权限另有一套判定） */
    private boolean isManagementMode(HttpServletRequest request) {
        String mode = request.getHeader(MODE_HEADER);
        return mode != null && MODE_MANAGEMENT.equalsIgnoreCase(mode.trim());
    }

    private static java.util.Set<AdminPermission> needed(RequirePermission required) {
        java.util.Set<AdminPermission> set = new java.util.LinkedHashSet<>();
        set.add(required.value());
        java.util.Collections.addAll(set, required.anyOf());
        return set;
    }

    private static boolean holdsAny(AdminPrincipal principal, java.util.Set<AdminPermission> perms) {
        for (AdminPermission p : perms) {
            if (principal.has(p)) return true;
        }
        return false;
    }

    private boolean isGovernance(AdminPermission permission) {
        return GOVERNANCE_PERMISSIONS.contains(permission.name());
    }

    private boolean reject(HttpServletResponse response, int status, String message) throws Exception {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":" + status + ",\"message\":\"" + escape(message) + "\"}");
        return false;
    }

    private String escape(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
