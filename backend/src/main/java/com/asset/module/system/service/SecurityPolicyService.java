package com.asset.module.system.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.system.entity.SecurityPolicy;
import com.asset.module.system.mapper.SecurityPolicyMapper;
import com.asset.security.AdminPrincipal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 安全策略（单行配置 {@code sys_security_policy.id = 1}）。
 *
 * <p>为什么必须服务端化：这些阈值以前只存在浏览器 localStorage 里，
 * 换个浏览器就回默认值、直接调接口也不受约束——「密码至少 8 位」只在页面上成立，
 * 等于没有策略。现在：
 * <ul>
 *   <li>登录锁定阈值由 {@code AuthService} 每次现读（改完立即生效，不用重启）；</li>
 *   <li>密码强度由 {@code assertPasswordPolicy} 现读；</li>
 *   <li>MFA / 双人复核开关由敏感操作入口现读；</li>
 *   <li>改策略本身写审计（前后值都留），只允许系统管理员。</li>
 * </ul>
 *
 * <p>取值都做了范围收敛：策略配成 0 或负数会直接把登录锁死 / 让密码无下限，
 * 这类"配置即故障"的输入必须在写入口就挡住，而不是等出事再排查。
 */
@Service
public class SecurityPolicyService {

    /** 固定单行 */
    private static final long POLICY_ID = 1L;

    private final SecurityPolicyMapper policyMapper;
    private final AdminOperationLogger operationLogger;

    public SecurityPolicyService(SecurityPolicyMapper policyMapper,
                                 AdminOperationLogger operationLogger) {
        this.policyMapper = policyMapper;
        this.operationLogger = operationLogger;
    }

    /** 当前策略（缺行时返回内置默认值，保证读接口永远可用） */
    public Map<String, Object> current() {
        SecurityPolicy p = load();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("idleMinutes", p.getIdleMinutes());
        data.put("maxFailedAttempts", p.getMaxFailedAttempts());
        data.put("lockMinutes", p.getLockMinutes());
        data.put("passwordMinLength", p.getPasswordMinLength());
        data.put("requireComplexity", flag(p.getRequireComplexity()));
        data.put("passwordMaxAgeDays", p.getPasswordMaxAgeDays());
        data.put("mfaForSensitive", flag(p.getMfaForSensitive()));
        data.put("trustedDeviceDays", p.getTrustedDeviceDays() == null ? 0 : p.getTrustedDeviceDays());
        data.put("dualApproval", flag(p.getDualApproval()));
        data.put("forceDisableDailyLimit", p.getForceDisableDailyLimit());
        data.put("updatedBy", p.getUpdatedBy());
        return data;
    }

    /** 供其它服务直接取实体（登录、密码校验、敏感操作） */
    public SecurityPolicy load() {
        SecurityPolicy p = policyMapper.selectById(POLICY_ID);
        if (p == null) {
            // 兜底：库被清过也不能让登录直接 500
            p = new SecurityPolicy();
            p.setId(POLICY_ID);
            p.setIdleMinutes(30);
            p.setMaxFailedAttempts(5);
            p.setLockMinutes(10);
            p.setPasswordMinLength(8);
            p.setRequireComplexity(1);
            p.setPasswordMaxAgeDays(90);
            p.setMfaForSensitive(1);
            p.setTrustedDeviceDays(0);
            p.setDualApproval(1);
            p.setForceDisableDailyLimit(5);
        }
        return p;
    }

    /**
     * 修改策略：**仅系统管理员**。
     *
     * <p>只接受"改哪几项"，未传的字段保持原值——避免前端漏字段把策略意外清零。
     */
    @Transactional
    public Map<String, Object> update(Map<String, Object> patch, AdminPrincipal actor) {
        if (actor == null || !actor.isSystem()) {
            throw BusinessException.forbidden("只有系统管理员可以调整安全策略");
        }
        SecurityPolicy before = load();
        String beforeJson = snapshot(before);

        SecurityPolicy next = load();
        next.setIdleMinutes(intOf(patch, "idleMinutes", next.getIdleMinutes(), 0, 240));
        next.setMaxFailedAttempts(intOf(patch, "maxFailedAttempts", next.getMaxFailedAttempts(), 3, 10));
        next.setLockMinutes(intOf(patch, "lockMinutes", next.getLockMinutes(), 1, 120));
        next.setPasswordMinLength(intOf(patch, "passwordMinLength", next.getPasswordMinLength(), 6, 32));
        next.setPasswordMaxAgeDays(intOf(patch, "passwordMaxAgeDays", next.getPasswordMaxAgeDays(), 0, 365));
        next.setForceDisableDailyLimit(intOf(patch, "forceDisableDailyLimit",
                next.getForceDisableDailyLimit(), 0, 20));
        next.setRequireComplexity(boolOf(patch, "requireComplexity", before.getRequireComplexity()));
        next.setMfaForSensitive(boolOf(patch, "mfaForSensitive", before.getMfaForSensitive()));
        // 0 = 关闭信任设备；上限 90 天，太长等于把二次验证取消掉
        next.setTrustedDeviceDays(intOf(patch, "trustedDeviceDays",
                next.getTrustedDeviceDays() == null ? 0 : next.getTrustedDeviceDays(), 0, 90));
        next.setDualApproval(boolOf(patch, "dualApproval", before.getDualApproval()));
        next.setUpdatedBy(actor.username());

        policyMapper.updateById(next);

        operationLogger.log(actor, "系统", "SECURITY_POLICY", "系统", "安全策略",
                "修改安全策略", "变更字段见前后值",
                beforeJson, snapshot(next));
        return current();
    }

    // ------------------------------------------------------------------

    private static boolean flag(Integer v) {
        return v != null && v == 1;
    }

    private static Integer boolOf(Map<String, Object> patch, String key, Integer fallback) {
        Object v = patch == null ? null : patch.get(key);
        if (v == null) return fallback;
        if (v instanceof Boolean b) return b ? 1 : 0;
        return "true".equalsIgnoreCase(String.valueOf(v)) ? 1 : 0;
    }

    /** 取整数并收敛到 [min,max]：越界直接拒绝，不做静默截断（否则用户以为改了、实际没改） */
    private static Integer intOf(Map<String, Object> patch, String key, Integer fallback,
                                 int min, int max) {
        Object v = patch == null ? null : patch.get(key);
        if (v == null) return fallback;
        int value;
        try {
            value = v instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw BusinessException.badRequest("「" + key + "」必须是整数");
        }
        if (value < min || value > max) {
            throw BusinessException.badRequest("「" + key + "」需在 " + min + "~" + max + " 之间");
        }
        return value;
    }

    private static String snapshot(SecurityPolicy p) {
        return "idle=" + p.getIdleMinutes()
                + ",maxFailed=" + p.getMaxFailedAttempts()
                + ",lock=" + p.getLockMinutes()
                + ",pwdMin=" + p.getPasswordMinLength()
                + ",complexity=" + p.getRequireComplexity()
                + ",pwdMaxAge=" + p.getPasswordMaxAgeDays()
                + ",mfa=" + p.getMfaForSensitive()
                + ",dual=" + p.getDualApproval()
                + ",forceLimit=" + p.getForceDisableDailyLimit();
    }
}
