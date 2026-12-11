package com.asset.module.recovery.dto;

/** 离线恢复请求（匿名接口，请求体里的角色一律不参与鉴权）。 */
public record RecoveryRequest(
        String username,
        String code,
        String approverUsername,
        String approverPassword,
        String newPassword
) {
}
