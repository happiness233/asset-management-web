package com.asset.module.system.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 敏感操作双人复核单（表 {@code sys_sensitive_approval}）。
 *
 * <p>为什么必须落库：复核的意义是"另一个人看过、并且能证明他看过"。
 * 只存在前端的工作流一旦刷新就消失，事后审计拿不出任何证据，
 * 而且"批准后执行"必须真正更新数据库。
 */
@Data
@TableName("sys_sensitive_approval")
public class SensitiveApproval {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** DELETE_ADMIN / TOGGLE_ADMIN / RESET_ADMIN_PWD */
    private String action;

    private Long targetId;

    private String targetName;

    private String summary;

    /** 执行所需参数（密码以密文存，执行后立即清空） */
    private String payloadJson;

    private String requestedBy;

    private Long requestedById;

    private LocalDateTime requestedAt;

    private LocalDateTime expiresAt;

    /** PENDING / APPROVED / REJECTED / EXPIRED / EXECUTED / FAILED */
    private String status;

    private String reviewedBy;

    private Long reviewedById;

    private LocalDateTime reviewedAt;

    private String remark;

    /** 执行结果（成功为空，失败为原因） */
    private String result;

    private Integer mfaVerified;
}
