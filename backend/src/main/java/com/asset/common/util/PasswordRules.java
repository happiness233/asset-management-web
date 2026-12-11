package com.asset.common.util;

import com.asset.common.exception.BusinessException;

/**
 * 登录密码强度校验（**唯一事实源**）。
 *
 * <p>规则来自 {@code sys_security_policy}，不写死在代码里；缺配置时按 8 位 + 必须复杂度兜底，
 * 保证不会因为策略行丢失而放过弱密码。
 *
 * <p>抽成静态工具的原因：注册、管理员重置、密码找回三条链路要用同一套规则，
 * 以前只在 `AdminAccountService` 里有一份私有实现，别处只能复制，最后必然漂移。
 */
public final class PasswordRules {

    private PasswordRules() {
    }

    /**
     * @param password          明文密码
     * @param minLength         最小长度（策略值，可为 null → 8）
     * @param requireComplexity 是否要求特殊字符（可为 null → 要求）
     */
    public static void assertStrong(String password, Integer minLength, Boolean requireComplexity) {
        if (password == null || password.isBlank()) {
            throw BusinessException.badRequest("请输入密码");
        }
        int min = minLength == null ? 8 : minLength;
        boolean needComplex = requireComplexity == null || requireComplexity;

        if (password.length() < min) {
            throw BusinessException.badRequest("密码至少 " + min + " 位");
        }
        if (!password.matches(".*[A-Za-z].*") || !password.matches(".*\\d.*")) {
            throw BusinessException.badRequest("密码需同时包含字母与数字");
        }
        if (needComplex && password.matches("^[A-Za-z0-9]+$")) {
            throw BusinessException.badRequest("密码需包含特殊字符（如 !@#$%）");
        }
        if (password.matches("(?i)^(admin|password|qwerty|123456).*")) {
            throw BusinessException.badRequest("密码过于简单，请更换");
        }
    }
}
