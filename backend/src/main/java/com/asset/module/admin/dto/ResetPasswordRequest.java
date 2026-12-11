package com.asset.module.admin.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 重置管理员密码。
 *
 * <p>{@code mfaCode} 由服务端 MFA 服务校验（TOTP 或一次性恢复码）；
 * 策略要求二次验证时必须提供，否则拒绝。
 */
public record ResetPasswordRequest(
        @NotBlank(message = "请输入新密码") String password,
        String mfaCode
) {
}
