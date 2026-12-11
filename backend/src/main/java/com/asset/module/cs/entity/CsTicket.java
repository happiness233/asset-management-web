package com.asset.module.cs.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 客服工单（表 {@code cs_ticket}）。
 *
 * <p>一条工单 = 一个用户的一次咨询，回复流水在 {@link CsTicketMessage}。
 * <b>不复用 sys_message</b>：那是单向通知，没有状态、认领人、会话线程和内部备注，
 * 拿它当会话存储会让“谁在什么时候回了什么”无从追溯。
 *
 * <p>两个未读计数放在工单上而不是每次 COUNT 消息表：列表页要展示几十条工单，
 * 逐条子查询会在数据多起来后明显变慢。
 */
@Data
@TableName("cs_ticket")
public class CsTicket {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 工单号 CSyyyyMMdd-xxxx，给用户和坐席口头引用 */
    private String ticketNo;

    private Long userId;
    /** 冗余展示名：用户改名后历史工单仍能看清是谁 */
    private String userName;

    /** 咨询分类：ASSET / QUALIFICATION / AUCTION / CONSIGN / OTHER */
    private String category;

    private String subject;
    /** NEW / FOLLOWING / RESOLVED / CLOSED */
    private String status;

    private Long handlerId;
    private String handlerName;

    /** 可选：关联的挂牌 / 法拍场次，用户从详情页咨询时预填 */
    private Long listingId;
    private Long sessionId;

    /** NORMAL / URGENT */
    private String priority;
    private LocalDateTime slaDueAt;

    private Integer unreadUser;
    private Integer unreadAdmin;
    private LocalDateTime lastMessageAt;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime closedAt;
}
