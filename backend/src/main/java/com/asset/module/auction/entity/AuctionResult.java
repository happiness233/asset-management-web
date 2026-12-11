package com.asset.module.auction.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 法院裁定结果：平台只做录入，不组织竞价、不裁定成交 */
@Data
@TableName("auction_result")
public class AuctionResult {
    /** auction_result 的主键就是场次 ID（1:1），没有单独的 id 列 */
    @TableId("session_id")
    private Long sessionId;
    private String outcome;
    private BigDecimal dealPrice;
    private Long buyerSignupId;
    private String rulingUrl;
    private Long confirmedBy;
    private LocalDateTime confirmedAt;
}
