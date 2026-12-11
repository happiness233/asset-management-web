package com.asset.module.admin.service;

import com.asset.security.AdminPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 被拒绝操作的审计留痕（v5.106）。
 *
 * <p>为什么单独一个类：正常业务日志走 {@link AdminOperationLogger}（同事务、success=1、
 * 记的是"真正生效的操作"）；而**越权尝试根本走不到业务方法**——在拦截器层就被 403 拦了，
 * 原来的日志体系一条都不会留。审计上恰恰需要回答"谁试过、试了什么、为什么被拒"，
 * 所以补这一条：**只读账号尝试写操作 / 敏感读被拒时，写一条 success=0 的日志**。
 *
 * <p>写入必须独立、吞异常：
 * <ul>
 *   <li>不参与业务事务（业务已被拦，没有事务可挂）；</li>
 *   <li>写失败只告警、绝不影响拦截本身——审计是附带价值，不能因为日志表故障放行请求。</li>
 * </ul>
 *
 * <p>范围刻意收窄为"只读账号 + 敏感动作"，不记所有 403：否则权限不足、治理模式等
 * 高频拒绝会把日志表刷爆，也会让真正需要追责的越权尝试淹没在噪音里。
 */
@Component
public class DeniedAuditLogger {

    private static final Logger log = LoggerFactory.getLogger(DeniedAuditLogger.class);

    private final JdbcTemplate jdbcTemplate;

    public DeniedAuditLogger(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * @param operationType 前端登记过的操作类型（如 ADMIN_REVEAL 对应的 REVEAL）；可为 null
     * @param module        模块中文名（如「资产管理」「认证中心」）
     * @param action        被拒的动作（如「标记成交」「查看证件明文」）
     * @param reason        拒绝原因（与返回给前端的 message 一致）
     */
    public void deny(AdminPrincipal actor, HttpServletRequest request,
                     String operationType, String module, String action, String reason) {
        deny(actor, request, operationType, module, action, reason, null);
    }

    /**
     * 同上，但允许业务层指定对象名——Service 层拿不到 HttpServletRequest，
     * 只有业务对象名（如「账号 @zhangsan」），用它填 target_name 比留空可查。
     */
    public void deny(AdminPrincipal actor, HttpServletRequest request,
                     String operationType, String module, String action, String reason,
                     String targetOverride) {
        if (actor == null || !actor.readOnly()) return;
        try {
            String method = request == null ? "" : request.getMethod();
            String path = request == null ? "" : request.getRequestURI();
            String target = targetOverride != null && !targetOverride.isBlank()
                    ? targetOverride : (method + " " + path).trim();
            // 敏感读的调用方已经给了精确类型（REVEAL / VIEW_MATERIAL）；
            // 写操作拿到的是权限码（ASSET / USER / ADMIN），必须按 action 翻成真实动作类型，
            // 否则日志页只会显示原始大写串、筛选器也选不到。
            String type = AuditActions.contains(operationType)
                    ? operationType : AuditActions.typeOfAction(action);
            String targetType = AuditActions.contains(operationType)
                    ? ("VIEW_MATERIAL".equals(type) || "REVEAL".equals(type) ? "审核材料" : "账号")
                    : AuditActions.targetTypeOfAction(action);
            String detail = "只读账号尝试" + action + "，被服务端拒绝：" + reason;
            jdbcTemplate.update(
                    "INSERT INTO sys_operation_log (user_id, username, operator_role, module,"
                            + " operation_type, target_type, target_name, domain, operation, params,"
                            + " ip, user_agent, success, before_value, after_value, error_msg, created_at)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, 'ADMIN', ?, ?, ?, ?, 0, ?, ?, ?, ?)",
                    actor.accountId(), actor.username(), actor.adminRole(), module,
                    type, targetType, target, "尝试" + action, detail,
                    actor.ip(), actor.userAgent(),
                    "未执行（只读账号，保持原状）", "未执行（只读权限拒绝，数据未变更）", reason,
                    LocalDateTime.now());
        } catch (Exception e) {
            log.warn("写只读拒绝审计失败（不影响拦截）：{} - {}", action, e.toString());
        }
    }
}
