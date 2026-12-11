package com.asset.module.admin.dto;

import java.util.List;

/**
 * 修改管理员（部分更新语义）。
 *
 * <p>字段为 {@code null} 表示「本次不修改」，不是「清空」：
 * <ul>
 *   <li>{@code permissions} 传空数组 = 清空权限；传 {@code null} = 不动；</li>
 *   <li>{@code permissionExpireAt} 传空串 = 清除到期时间（改为长期）；{@code null} = 不动；</li>
 *   <li>{@code scopeRegions} 传空数组 = 全部区域；{@code null} = 不动。</li>
 * </ul>
 *
 * <p>为什么需要区分：同一个接口既承载"改显示名"也承载"调权限"，
 * 若把 {@code null} 当成清空，只改昵称的请求会把权限一并抹掉。
 */
public record AdminUpdateRequest(
        String nickname,
        String phone,
        String adminRole,
        List<String> permissions,
        String permissionExpireAt,
        Boolean readOnly,
        List<String> scopeRegions,
        /** 动态口令（或备用恢复码）：修改管理员信息/权限属敏感操作，策略开启时必填 */
        String mfaCode
) {
}
