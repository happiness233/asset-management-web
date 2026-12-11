package com.asset.module.message.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 系统消息（表 {@code sys_message}）：前台「个人中心 → 系统消息」。
 *
 * <p><b>消息域隔离</b>：这张表只发给个人 / 企业用户，
 * 后台待办与管理员之间的沟通走 {@code sys_admin_notice}（协同消息），
 * 两者存储与入口都不同，绝不复用。
 */
@Data
@TableName("sys_message")
public class SysMessage {

    public static final String TYPE_SYSTEM = "SYSTEM";
    public static final String TYPE_ENTERPRISE = "ENTERPRISE";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String msgType;

    private String title;

    private String content;

    private String link;

    private Integer isRead;

    private LocalDateTime readAt;

    /** 用户删除的站内信：逻辑删除，列表不再返回，数据仍留库备查 */
    private Integer deleted;

    private LocalDateTime deletedAt;

    private LocalDateTime createdAt;
}
