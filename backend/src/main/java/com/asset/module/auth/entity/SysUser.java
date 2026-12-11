package com.asset.module.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 系统用户（表 {@code sys_user}，30 张表之一）。
 *
 * <p>字段与前端 {@code SysUser} 基本对应，差异集中在两处，转换统一放在
 * {@code UserVO} 里，实体本身不做展示层适配：
 * <ul>
 *   <li>{@code status} 库中是 1/0，前端是 {@code NORMAL / DISABLED}；</li>
 *   <li>{@code deleted = 1} 需表达为 {@code DELETED}（逻辑删除后仍占用户名/手机号）。</li>
 * </ul>
 *
 * <p>密码只存 BCrypt 哈希，永不出现在任何响应体里。
 */
@Data
@TableName("sys_user")
public class SysUser {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String username;

    /** BCrypt 哈希，禁止明文、禁止返回给前端 */
    private String password;

    private String nickname;

    private String realName;

    private String phone;

    private String email;

    private String avatar;

    /** USER / ENTERPRISE / ADMIN */
    private String role;

    /** PERSONAL / ENTERPRISE */
    private String userType;

    /** 企业单位名称（营业执照全称，仅企业账号有值） */
    private String company;

    /** 企业经办人职务（选填，仅企业账号有值） */
    private String contactTitle;

    /** SYSTEM / SUPER / ADMIN（仅 role=ADMIN 时有值） */
    private String adminRole;

    /** 运营管理员的模块权限（JSON 数组，如 ["REVIEW","ASSET"]） */
    private String permissionsJson;

    /** 临时授权到期时间，到期即视为无权限 */
    private LocalDateTime permissionExpireAt;

    /** 只读账号：可查看、不能写 */
    private Integer readOnly;

    /** NONE / PENDING / APPROVED / REJECTED */
    private String enterpriseStatus;

    /** NONE / PENDING / APPROVED / REJECTED */
    private String identityStatus;

    /** 实名认证提交时间 */
    private LocalDateTime identitySubmittedAt;

    /** 身份证号（AES 密文，绝不明文落库、绝不返回前端） */
    private String idCard;

    /**
     * 身份证号的 SHA-256 哈希，用于「一证一号」唯一校验。
     *
     * <p>不能拿密文比：AES-GCM 每次加密 IV 不同，同一明文密文也不同。
     * 驳回时必须置 NULL，否则本人也无法重新提交（活锁）。
     */
    private String idCardKey;

    /** 身份证人像面（实名材料） */
    private String idCardFrontUrl;

    /** 身份证国徽面（实名材料） */
    private String idCardBackUrl;

    /** 平台邀请码（企业注册时使用） */
    private String inviteCode;

    /** 统一社会信用代码（企业认证时提交） */
    private String creditCode;

    /** 营业执照扫描件（企业资质材料） */
    private String licenseUrl;

    /** 经办人授权委托书（企业资质材料） */
    private String authLetterUrl;

    /** 企业资质提交时间 */
    private LocalDateTime enterpriseSubmittedAt;

    /** 注销申请状态：NONE / PENDING / APPROVED / REJECTED */
    private String cancelStatus;

    /** 用户填写的注销原因 */
    private String cancelReason;

    /** 注销申请时间（用于 7 天冷静期计算） */
    private LocalDateTime cancelRequestedAt;

    /** 注销审核意见（驳回原因） */
    private String cancelReviewRemark;

    private LocalDateTime cancelHandledAt;

    /** 1 正常 / 0 禁用（封禁） */
    private Integer status;

    private String banReason;

    private LocalDateTime bannedAt;

    private Long bannedBy;

    /** 解封申请状态：NONE / PENDING / APPROVED / REJECTED */
    private String unbanStatus;

    private String unbanReason;

    private LocalDateTime unbanRequestedAt;

    private String unbanRequestedBy;

    private String unbanReviewRemark;

    private LocalDateTime unbanHandledAt;

    private LocalDateTime lastLoginAt;

    private String lastLoginIp;

    private String lastLoginUa;

    /** 连续登录失败次数，达到安全策略阈值即锁定 */
    private Integer failedAttempts;

    /** 锁定截止时间，未到期前不校验密码 */
    private LocalDateTime lockedUntil;

    /** 会话版本号：改密 / 重置密码 / 封禁 / 注销时 +1，已签发 token 立即失效 */
    private Integer tokenVersion;

    /** TOTP 密钥（AES-GCM 密文）；为空表示未生成 */
    private String mfaSecret;

    /** TOTP 绑定完成时间；为空表示"生成了密钥但没验证通过"，不能用于校验 */
    private LocalDateTime mfaBoundAt;

    /** 最近一次修改密码时间；为空时按 createdAt 起算（老库升级不误判为已过期） */
    private LocalDateTime passwordChangedAt;

    /** 数据范围：负责区域枚举数组（JSON，空=全部区域） */
    private String scopeRegions;

    /** 关键操作是否启用动态口令（TOTP 未接入，字段先落库） */
    private Integer mfaEnabled;

    @TableLogic
    private Integer deleted;

    private LocalDateTime deletedAt;

    private String deleteReason;

    /** 执行注销的操作人 */
    private Long deletedBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
