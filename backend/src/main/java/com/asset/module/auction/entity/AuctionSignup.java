package com.asset.module.auction.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 法拍报名（表 auction_signup）。
 *
 * <p>绝不用 lead(lead_type=BID) 代替：报名是资格登记，不是购房意向，
 * 也不能进入 LOCKED / DEALT 或任何标记成交接口。
 */
@Data
@TableName("auction_signup")
public class AuctionSignup {
    private Long id;
    private String signupNo;
    private Long listingId;
    private Long assetId;
    private Long sessionId;
    private Long userId;
    private String realName;
    private String phone;
    /** 只存脱敏值 */
    private String idCard;
    private String company;
    private Integer depositPaid;
    private String bidderNo;
    private String preCheckBy;
    private String signupStatus;
    private String reviewRemark;
    private Long reviewerId;
    private LocalDateTime reviewedAt;
    private String remark;
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
