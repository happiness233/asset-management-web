package com.asset.module.auction.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 法拍场次（表 auction_session）。一场拍卖一个场次，不复用出售/招商的线索与成交链路。 */
@Data
@TableName("auction_session")
public class AuctionSession {
    private Long id;
    private Long listingId;
    private Integer round;
    private BigDecimal startPrice;
    private BigDecimal deposit;
    private BigDecimal evaluationPrice;
    private BigDecimal bidIncrement;
    private LocalDateTime signupStart;
    private LocalDateTime signupEnd;
    private LocalDateTime auctionTime;
    private String courtName;
    private String caseNo;
    private String announcementUrl;
    private String rulingUrl;
    private String status;
    private Integer deleted;
    private LocalDateTime deletedAt;
    private String deleteReason;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
