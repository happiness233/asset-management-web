package com.asset.security;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.Set;

/**
 * 服务端会话主体（由 JWT / 会话表解析得到，**绝不接受请求体里的角色**）。
 *
 * @param accountId          账号 ID
 * @param username           登录账号
 * @param adminRole          SYSTEM / SUPER / ADMIN
 * @param permissions        该账号实际生效的模块权限（SYSTEM / SUPER 可传全量）
 * @param permissionExpireAt 临时授权到期时间，到期即视为无权限
 * @param readOnly           只读账号：可查看，不能写
 * @param ip                 来源 IP（审计用）
 * @param userAgent          来源 UA（审计用）
 * @param userType           账号类型：PERSONAL / ENTERPRISE（功能开关按角色分码时用）
 */
public record AdminPrincipal(
        Long accountId,
        String username,
        String adminRole,
        Set<AdminPermission> permissions,
        LocalDateTime permissionExpireAt,
        boolean readOnly,
        String ip,
        String userAgent,
        String userType
) {

    public AdminPrincipal {
        permissions = permissions == null
                ? Collections.emptySet()
                : Collections.unmodifiableSet(permissions);
    }

    public boolean isSystem() {
        return "SYSTEM".equals(adminRole);
    }

    public boolean isSuper() {
        return "SUPER".equals(adminRole);
    }

    /** 临时授权到期后自动回收：不需要人工再点一次「收回」 */
    public boolean permissionExpired() {
        return permissionExpireAt != null && LocalDateTime.now().isAfter(permissionExpireAt);
    }

    /** 实际生效的权限（过期即空） */
    public Set<AdminPermission> effectivePermissions() {
        if (isSystem() || isSuper()) return Set.of(AdminPermission.values());
        if (permissionExpired()) return Collections.emptySet();
        return permissions;
    }

    public boolean has(AdminPermission permission) {
        return effectivePermissions().contains(permission);
    }
}
