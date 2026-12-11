package com.asset.module.admin.dto;

import com.asset.module.auth.entity.SysUser;
import com.asset.security.AdminPermission;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理员列表行（后台「系统管理 → 管理员」页）。
 *
 * <p>与前端 {@code AccountRow} 对齐。刻意只暴露管理页需要的字段：
 * 身份证号、资质材料、密码哈希一律不出现在这里——管理员账号不是审核对象，
 * 把一个"万能账号列表"做成大而全的 VO，迟早会有人在别的页面复用它并顺手带出敏感字段。
 *
 * <p>状态口径与 {@code UserVO} 一致：{@code deleted=1} 优先表达为 DELETED。
 */
public record AdminAccountVO(
        Long id,
        String username,
        String displayName,
        String realName,
        String phone,
        String role,
        String adminRole,
        /** 配置的模块权限（未配置时为空，读取方应按 adminRole 判断默认值） */
        List<String> permissions,
        /** 实际生效的权限：临时授权过期即为空；SYSTEM / SUPER 为全量 */
        List<String> permissionsInEffect,
        boolean permissionExpired,
        LocalDateTime permissionExpireAt,
        boolean readOnly,
        List<String> scopeRegions,
        LocalDateTime lastLoginAt,
        String lastLoginIp,
        Integer failedAttempts,
        LocalDateTime lockedUntil,
        boolean mfaEnabled,
        /** 是否已生成离线恢复码（只显示有无，不含内容；本期未接，恒为 false） */
        boolean hasRecoveryCode,
        String status,
        String banReason,
        LocalDateTime bannedAt,
        String identityStatus,
        String enterpriseStatus,
        String unbanStatus,
        LocalDateTime createdAt
) {

    /** 未配置权限时的默认值：除账号治理外的全部业务模块（与 AdminPermission.defaultForAdmin 一致） */
    public static List<String> defaultPermissions() {
        return AdminPermission.defaultForAdmin().stream().map(Enum::name).toList();
    }

    public static String statusOf(SysUser u) {
        if (u.getDeleted() != null && u.getDeleted() == 1) return "DELETED";
        if (u.getStatus() != null && u.getStatus() == 0) return "DISABLED";
        return "NORMAL";
    }
}
