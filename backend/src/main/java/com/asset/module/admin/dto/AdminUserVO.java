package com.asset.module.admin.dto;

import java.time.LocalDateTime;

/**
 * 后台账号行（用户管理 / 企业管理共用）。
 *
 * <p>字段名与前端 {@code AccountRow} 一一对应——两个页面共用同一个表格组件与筛选条，
 * 分开定义两套 VO 只会让"用户有、企业没有"的字段在两边漂移。
 *
 * <p>敏感信息口径：身份证号只给**脱敏值**，手机号同样只给脱敏值（列表与详情都不下发完整号，
 * 完整号一律走 `/api/admin/identities/{id}/sensitive`——那里有确认、审计与只读拦截）；
 * 证件照地址只在详情接口返回（列表不下发），与审核中心、实名审核保持一致。
 */
public record AdminUserVO(
        Long id,
        String username,
        /** 展示名：个人取昵称，企业取单位名称 */
        String displayName,
        String realName,
        /** 手机号（前 3 后 4，中间四星），完整号只走敏感读接口 */
        String phone,
        String role,
        String userType,
        /** NORMAL / DISABLED / DELETED */
        String status,
        String banReason,
        LocalDateTime bannedAt,
        String deleteReason,
        LocalDateTime deletedAt,
        LocalDateTime createdAt,

        // ---- 认证 ----
        String identityStatus,
        String identityRejectReason,
        String idCardMasked,
        String idCardFrontUrl,
        String idCardBackUrl,
        LocalDateTime identitySubmittedAt,
        String company,
        String creditCode,
        String contactTitle,
        String enterpriseStatus,
        String inviteCode,
        /** 企业资质驳回原因（存申请单，不在 sys_user） */
        String rejectReason,
        String licenseUrl,
        String authLetterUrl,
        LocalDateTime enterpriseSubmittedAt,

        // ---- 统计 ----
        long publishedCount,
        long leadCount,
        long favoriteCount,

        // ---- 注销申请 ----
        String cancelStatus,
        String cancelReason,
        LocalDateTime cancelRequestedAt,
        String cancelReviewRemark,
        LocalDateTime cancelHandledAt,
        long cancelDaysLeft,

        // ---- 解封申请 ----
        String unbanStatus,
        String unbanReason,
        LocalDateTime unbanRequestedAt,
        String unbanRequestedBy,
        String unbanReviewRemark,

        // ---- 登录与安全 ----
        LocalDateTime lastLoginAt,
        String lastLoginIp,
        Integer failedAttempts,
        LocalDateTime lockedUntil,
        Boolean mfaEnabled
) {
}
