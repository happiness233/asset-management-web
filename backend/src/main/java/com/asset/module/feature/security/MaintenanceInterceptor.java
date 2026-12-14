package com.asset.module.feature.security;

import com.asset.module.feature.service.FeatureSwitchService;
import com.asset.module.feature.service.MaintenanceService;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;

/**
 * 站点维护拦截器：维护页开关打开时，全站 API 只放 SYSTEM 管理员。
 *
 * <p>为什么服务端必须拦：前端跳维护页只是体验，直接构造请求、收藏的接口、
 * 旧标签页都能绕过。真正的裁决在这里，返回 423 与功能开关一致。
 *
 * <p>放行的三类（否则管理员进不来、前端也读不到维护态）：
 * <ol>
 *   <li>{@code /api/portal/maintenance}：前端启动要先问是否维护，否则永远进不了维护页；</li>
 *   <li>{@code /api/auth/login}：SYSTEM 要能登录进后台关掉维护开关；</li>
 *   <li>{@code /api/auth/recover-system}：SYSTEM 被锁死时的离线双人恢复，最后一道自救通道。</li>
 * </ol>
 * 静态资源（/files/**）与前后台页面本体不走 /api/，由前端路由守卫处理。
 */
@Component
public class MaintenanceInterceptor implements HandlerInterceptor {

    private final MaintenanceService maintenance;
    private final FeatureSwitchService features;

    public MaintenanceInterceptor(MaintenanceService maintenance, FeatureSwitchService features) {
        this.maintenance = maintenance;
        this.features = features;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        String path = request.getRequestURI();
        if (path == null || !path.startsWith("/api/")) return true;
        boolean inMaintenance = maintenance.enabled() || features.accessClosed();
        if (!inMaintenance) return true;

        // SYSTEM 管理员穿透：维护期间唯一能进后台改开关的身份
        AdminPrincipal principal = AuthContext.get();
        if (principal != null && principal.isSystem()) return true;

        // 放行前端判定维护态、SYSTEM 登录、离线应急恢复
        if (path.equals("/api/portal/maintenance")
                || path.equals("/api/auth/login")
                || path.equals("/api/auth/recover-system")) {
            return true;
        }

        response.setStatus(423);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":42300,\"message\":\"站点维护中，暂时无法访问\",\"data\":null}");
        return false;
    }
}
