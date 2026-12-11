package com.asset.module.notice.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 后台协同消息（表 {@code sys_admin_notice}）。
 *
 * <p><b>为什么与 {@code sys_message} 分表</b>：这张表只在后台顶栏铃铛出现，
 * 接收人一定是管理员；而 {@code sys_message} 只发给个人 / 企业用户。
 * 混在一起会出现「用户端系统消息里塞进审核待办、链接还指向 /admin/**」，
 * 既越权又没人看。
 *
 * <p>{@code to_account_ids} 是 JSON 数组：非空时**优先于** {@code target_role}，
 * 用于「权限变更通知被操作人」这类只该本人看到的消息。
 */
@Data
@TableName("sys_admin_notice")
public class AdminNotice {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** UNBAN / ASSET_REVIEW / CANCEL / LOCK / CONSIGNMENT / MANUAL / SECURITY */
    private String kind;

    private String title;

    private String content;

    /** 后台深链；绝不允许指向前台用户页 */
    private String link;

    /** 系统事件为「系统」，手动发送为操作人昵称 */
    private String senderName;

    /** SYSTEM / SUPER / ADMIN */
    private String senderRole;

    /** SYSTEM / SUPER / ADMIN / ALL */
    private String targetRole;

    /** 定向接收人账号 ID 的 JSON 数组文本；NULL 表示按层级广播 */
    private String toAccountIds;

    private Long createdBy;

    private LocalDateTime createdAt;
}
