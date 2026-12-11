package com.asset.module.cs.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 工单回复流水：一条消息一行，永不修改正文（撤回也是新增系统消息） */
@Data
@TableName("cs_ticket_message")
public class CsTicketMessage {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long ticketId;

    /** USER / ADMIN / SYSTEM */
    private String senderType;
    private Long senderId;
    private String senderName;

    private String content;

    /** 1 = 内部备注，只给管理员看，下发用户时必须过滤 */
    private Integer internalOnly;

    private LocalDateTime readAt;
    private LocalDateTime createdAt;
}
