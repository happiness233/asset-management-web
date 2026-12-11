package com.asset.module.cert.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业资质申请（表 {@code sys_enterprise_apply}）。
 *
 * <p>与个人实名一样：一个账号一条（{@code uk_user_id}），驳回后覆盖重提，
 * 不堆流水行。企业资质决定"能不能发布资产"，所以材料必须齐（营业执照 + 授权委托书）。
 */
@Data
@TableName("sys_enterprise_apply")
public class EnterpriseApply {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    /** 单位名称（营业执照全称） */
    private String company;

    /** 统一社会信用代码（18 位，不含 I/O/S/V/Z） */
    private String creditCode;

    private String contactName;

    private String contactTitle;

    private String contactPhone;

    /** 注册使用的平台邀请码 */
    private String inviteCode;

    /** 营业执照扫描件 */
    private String licenseUrl;

    /** 法定代表人身份证 */
    private String legalIdUrl;

    /** 经办人授权委托书 */
    private String authLetterUrl;

    /** PENDING / APPROVED / REJECTED */
    private String status;

    private String rejectReason;

    private Long reviewerId;

    private LocalDateTime reviewedAt;

    @TableLogic
    private Integer deleted;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
