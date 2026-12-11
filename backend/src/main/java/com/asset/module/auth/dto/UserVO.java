package com.asset.module.auth.dto;

import com.asset.module.auth.entity.SysUser;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 登录用户视图（响应体）。
 *
 * <p>这是「前端能看到的账号信息」的唯一出口：实体里的 {@code password}、
 * {@code permissionsJson}、{@code idCard} 等敏感字段**不会**出现在这里。
 *
 * <p>v5.46：管理员登录后必须带回**实际生效的模块权限**，否则前端只能看到
 * role=ADMIN 却拿不到任何权限点，会表现为「菜单全空、什么都不能点」。
 * 权限以「生效值」下发（已扣掉过期授权），前端不该自己再推一遍层级规则。
 *
 * <p>状态映射：库中 {@code status=1/0} + {@code deleted=1} 三段式，
 * 前端只认 {@code NORMAL / DISABLED / DELETED}，转换收敛在 {@link #from} 一处。
 */
public record UserVO(
        Long id,
        String username,
        String nickname,
        String realName,
        String phone,
        String avatar,
        String role,
        String userType,
        String adminRole,
        String status,
        String banReason,
        String enterpriseStatus,
        String identityStatus,
        String inviteCode,
        String creditCode,
        String cancelStatus,
        LocalDateTime createdAt,

        // ---- 管理员权限（仅 role=ADMIN 有意义） ----
        /** 实际生效的模块权限；显式撤销全部时为 []，未配置时由服务端给默认值 */
        List<String> permissions,
        boolean readOnly,
        List<String> scopeRegions,
        LocalDateTime permissionExpireAt,
        boolean permissionExpired,

        // ---- 密码轮换（password_max_age_days） ----
        /** 密码到期时间；null = 当前策略不启用轮换 */
        LocalDateTime passwordExpireAt,
        /** 是否已过期。过期后前端提示改密，服务端拦截管理员的写操作 */
        boolean passwordExpired
) {

    /** 非管理员 / 不需要权限上下文时使用 */
    public static UserVO from(SysUser u) {
        return from(u, List.of(), false, List.of(), null, false);
    }

    public static UserVO from(SysUser u, List<String> permissions, boolean readOnly,
                              List<String> scopeRegions, LocalDateTime permissionExpireAt,
                              boolean permissionExpired) {
        return new UserVO(
                u.getId(),
                u.getUsername(),
                u.getNickname(),
                u.getRealName(),
                u.getPhone(),
                u.getAvatar(),
                u.getRole(),
                u.getUserType(),
                u.getAdminRole(),
                statusOf(u),
                u.getBanReason(),
                u.getEnterpriseStatus(),
                u.getIdentityStatus(),
                u.getInviteCode(),
                u.getCreditCode(),
                u.getCancelStatus(),
                u.getCreatedAt(),
                permissions == null ? List.of() : permissions,
                readOnly,
                scopeRegions == null ? List.of() : scopeRegions,
                permissionExpireAt,
                permissionExpired,
                null,
                false
        );
    }

    /** 补上密码轮换信息（策略判定只在 AuthService 一处，避免各调用点各算一遍） */
    public UserVO withPassword(LocalDateTime expireAt, boolean expired) {
        return new UserVO(id, username, nickname, realName, phone, avatar, role, userType, adminRole,
                status, banReason, enterpriseStatus, identityStatus, inviteCode, creditCode,
                cancelStatus, createdAt, permissions, readOnly, scopeRegions, permissionExpireAt,
                permissionExpired, expireAt, expired);
    }

    /** 逻辑删除优先于封禁：注销的账号即便 status 仍是 1，也必须提示「已注销」 */
    private static String statusOf(SysUser u) {
        if (u.getDeleted() != null && u.getDeleted() == 1) return "DELETED";
        if (u.getStatus() != null && u.getStatus() == 0) return "DISABLED";
        return "NORMAL";
    }
}
