package com.asset.module.lead.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 意向线索（表 {@code lead}）。
 *
 * <p>一条线索 = 一个真实用户对**某个发布**的一次留资。三个不能混的边界：
 * <ul>
 *   <li>法拍报名走 {@code auction_signup} 独立实体，**不写这张表**（leadType 的 BID 已废弃）；</li>
 *   <li>{@code user_id} 必须由服务端按 token 写入，绝不接受请求体指定他人 ID；</li>
 *   <li>{@code DEAL} 只能由成交接口写入，手工改状态不允许直接置成交。</li>
 * </ul>
 *
 * <p><b>表名必须加反引号</b>：{@code lead} 是 MySQL 保留字（LEAD 是窗口函数），
 * 不加反引号时 `SELECT ... FROM lead` 直接语法报错。这是本项目第二次踩这个坑（第一次在 DROP TABLE）。
 */
@Data
@TableName("`lead`")
public class Lead {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 线索编号，如 LD20260201120001 */
    private String leadNo;

    private Long listingId;

    /** 冗余资产 ID，便于按资产聚合 */
    private Long assetId;

    private Long userId;

    /** PURCHASE 购买 / RENT 承租 */
    private String leadType;

    private String contactName;

    private String contactPhone;

    private String contactWechat;

    private String company;

    private BigDecimal intentPrice;

    private String remark;

    /** NEW / FOLLOWING / VALID / INVALID / DEAL / CANCELLED / CLOSED */
    private String status;

    private Long handlerId;

    /** 跟进人展示名（冗余）：账号被停用/删除后，历史线索仍能看清当时是谁跟的 */
    private String handlerName;

    private LocalDateTime handledAt;

    private String source;

    @TableLogic
    private Integer deleted;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
