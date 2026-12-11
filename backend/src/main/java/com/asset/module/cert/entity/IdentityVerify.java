package com.asset.module.cert.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 个人实名认证申请（表 {@code sys_identity_verify}）。
 *
 * <p>一个账号只有一条记录（{@code uk_user_id}）：驳回后是**重新提交覆盖**，
 * 不是再插一条。历史提交记录要看审计日志，不靠这张表堆行——
 * 否则"这个人提交过 8 次"会把审核页变成流水账。
 *
 * <p>{@code id_card} 存 AES 密文，{@code id_card_masked} 供列表展示，
 * 唯一性校验走 {@code sys_user.id_card_key} 的哈希。
 */
@Data
@TableName("sys_identity_verify")
public class IdentityVerify {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String realName;

    /** AES 密文 */
    private String idCard;

    /** 脱敏号码，如 3301**********1234 */
    private String idCardMasked;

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
