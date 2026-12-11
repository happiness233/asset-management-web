package com.asset.module.system.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 安全策略（表 {@code sys_security_policy}，固定单行 {@code id=1}）。
 *
 * <p>登录失败锁定阈值从这里读，**不写死在代码里**：运营调整策略后无需重启。
 * 缺行时由 {@code AuthService} 兜底为默认值（5 次 / 10 分钟），保证登录不因配置缺失而不可用。
 */
@Data
@TableName("sys_security_policy")
public class SecurityPolicy {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 管理员会话空闲超时（分钟） */
    private Integer idleMinutes;

    /** 连续登录失败多少次后锁定 */
    private Integer maxFailedAttempts;

    /** 锁定时长（分钟） */
    private Integer lockMinutes;

    private Integer passwordMinLength;

    private Integer requireComplexity;

    private Integer passwordMaxAgeDays;

    private Integer mfaForSensitive;

    /** 信任设备天数：绑定口令后可在本机免二次验证，0=关闭 */
    private Integer trustedDeviceDays;

    private Integer dualApproval;

    private Integer forceDisableDailyLimit;

    private String updatedBy;
}
