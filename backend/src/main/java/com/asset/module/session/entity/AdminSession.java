package com.asset.module.session.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 管理员服务端会话（表 {@code sys_admin_session}）。 */
@Data
@TableName("sys_admin_session")
public class AdminSession {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** SHA-256(token)，不存 token 本身 */
    private String tokenHash;

    private Long accountId;

    private String adminRole;

    private String viewMode;

    private LocalDateTime issuedAt;

    private LocalDateTime lastActiveAt;

    private LocalDateTime expiresAt;

    private Integer tokenVersion;

    private String ip;

    private String userAgent;

    private LocalDateTime revokedAt;

    private String revokedReason;
}
