package com.asset.module.feature.security;

import com.asset.module.admin.service.DeniedAuditLogger;
import com.asset.module.feature.service.FeatureCatalog;
import com.asset.module.feature.service.FeatureSwitchService;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

/**
 * 功能开关拦截器（v5.87）：开关停用/只读时，接口层直接挡掉。
 *
 * <p>为什么必须放在服务端而不是只隐藏前端菜单：前端隐藏只是体验，
 * 收藏的链接、历史标签页、直接构造的请求都能绕过。真正的裁决在这里。
 *
 * <p>两条特殊约定：
 * <ol>
 *   <li><b>SYSTEM 可穿透读</b>：功能停用时系统管理员仍能 GET（排查问题需要看得见现场），
 *       但写操作照样拦截——否则"停用"对最该守规矩的账号反而无效；</li>
 *   <li><b>开关管理接口不在任何规则里</b>：一旦给自己套上开关，误操作后就再也打不开了。</li>
 * </ol>
 */
@Component
public class FeatureSwitchInterceptor implements HandlerInterceptor {

    private final FeatureSwitchService features;
    private final DeniedAuditLogger deniedAudit;
    private final AntPathMatcher matcher = new AntPathMatcher();

    public FeatureSwitchInterceptor(FeatureSwitchService features, DeniedAuditLogger deniedAudit) {
        this.features = features;
        this.deniedAudit = deniedAudit;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        String path = request.getRequestURI();
        String method = request.getMethod();
        if (path == null || !path.startsWith("/api/")) return true;

        // 下发敏感材料的 GET（证件照 / 营业执照 / 权属证明）先按路径拦，
        // 必须早于 rule 匹配与 code == null 的提前返回——这些接口的开关是「审核 / 用户管理」，
        // 有的根本没配规则，走不到后面的敏感读判断。不改 rule→code 映射，避免带偏开关语义。
        AdminPrincipal principal = AuthContext.get();
        if (principal != null && principal.readOnly() && isSensitiveMaterialGet(method, path)) {
            String reason = "当前账号为只读权限，不能查看审核材料";
            deniedAudit.deny(principal, request, "VIEW_MATERIAL", "材料查看", "查看证件照 / 权属证明", reason);
            return rejectReadOnly(response, reason);
        }

        String code = null;
        for (FeatureCatalog.Rule rule : FeatureCatalog.RULES) {
            boolean methodOk = "*".equals(rule.method()) || rule.method().equalsIgnoreCase(method);
            if (methodOk && matcher.match(rule.pattern(), path)) {
                code = rule.code();
                break;
            }
        }
        if (code == null) return true;

        // 角色相关功能（认证中心 / 我的客服 / 账号资料）：规则里写的是个人码，
        // 企业账号在这里换成企业码，两边的开关互不影响。
        code = FeatureCatalog.forRole(code, principal == null ? null : principal.userType());

        // 只读账号不能查看敏感信息（证件明文 / 完整手机号）。
        // 必须放在 blocks 之前：即使 ADMIN_REVEAL 是「启用」，只读账号也不该看到真实证件；
        // 否则演示账号能直接点开明文，靠运维记得关开关太不可靠。
        if (principal != null && principal.readOnly() && FeatureCatalog.SENSITIVE_READ.contains(code)) {
            String reason = "当前账号为只读权限，不能查看敏感信息";
            deniedAudit.deny(principal, request, "REVEAL", "敏感信息", "查看证件明文 / 完整手机号", reason);
            return rejectReadOnly(response, reason);
        }

        if (!features.blocks(code, method)) return true;

        // 系统管理员可以查看，但不能借查看之名改数据
        if (principal != null && principal.isSystem() && FeatureSwitchService.isReadMethod(method)) {
            return true;
        }
        return reject(response, code);
    }

    /**
     * 只读账号访问敏感读：返回 403 而不是功能停用的 423。
     * 语义上要区分清楚——功能是开着的，是**这个账号**没有查看明文的资格。
     */
    private boolean rejectReadOnly(HttpServletResponse response, String reason) throws Exception {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(
                "{\"code\":40300,\"message\":\"" + escape(reason) + "\",\"data\":null}");
        return false;
    }

    private boolean reject(HttpServletResponse response, String code) throws Exception {
        String state = features.effectiveState(code);
        String name = FeatureCatalog.find(code).map(FeatureCatalog.Def::name).orElse(code);
        String reason = null;
        LocalDate eta = null;
        try {
            var row = features.noticeOf(code);
            if (row != null) {
                reason = row.getReason();
                eta = row.getEta();
            }
        } catch (Exception ignored) {
            // 读不到原因不影响拦截，维护页会退回通用文案
        }
        // 文案拼完整：业务页的 catch 是 `ElMessage.error(e.message)`，
        // 拼在这里比让每个页面自己去查 reason/eta 更省事，也不会出现"操作失败"这种空话
        // 「敏感读」在只读下是**全拦**（否则等于没停），所以文案不能说"只能查看"
        boolean readable = FeatureCatalog.READONLY.equals(state)
                && !FeatureCatalog.SENSITIVE_READ.contains(code);
        StringBuilder msg = new StringBuilder(readable
                ? "该功能升级维护中，暂时只能查看"
                : "该功能升级维护中");
        if (reason != null && !reason.isBlank()) msg.append("：").append(reason.trim());
        if (eta != null) msg.append("（预计 ").append(eta).append(" 恢复）");
        String message = msg.toString();

        StringBuilder body = new StringBuilder();
        body.append("{\"code\":42300,\"message\":\"").append(escape(message)).append("\",\"data\":{")
                .append("\"feature\":\"").append(escape(code)).append("\",")
                .append("\"name\":\"").append(escape(name)).append("\",")
                .append("\"state\":\"").append(escape(state)).append("\",")
                .append("\"reason\":").append(reason == null ? "null" : "\"" + escape(reason) + "\"").append(',')
                .append("\"eta\":").append(eta == null ? "null" : "\"" + eta + "\"")
                .append("}}");

        response.setStatus(423);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(body.toString());
        return false;
    }

    /** 是否命中「下发敏感材料」的 GET（按 FeatureCatalog 登记的路径表） */
    private boolean isSensitiveMaterialGet(String method, String path) {
        if (!"GET".equalsIgnoreCase(method)) return false;
        for (String[] entry : FeatureCatalog.SENSITIVE_MATERIAL_GETS) {
            if (matcher.match(entry[1], path)) return true;
        }
        return false;
    }

    private String escape(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
