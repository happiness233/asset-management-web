package com.asset.module.recovery.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 离线应急恢复码（表 {@code sys_recovery_code}）；只存哈希，明文只在生成时展示一次。 */
@Data
@TableName("sys_recovery_code")
public class RecoveryCode {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long accountId;

    private String codeHash;

    private LocalDateTime createdAt;

    private LocalDateTime expiresAt;

    private LocalDateTime usedAt;

    private Long usedBy;
}
