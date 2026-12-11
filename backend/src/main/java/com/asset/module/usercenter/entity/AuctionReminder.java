package com.asset.module.usercenter.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 法拍开拍提醒订阅（表 {@code sys_auction_reminder}）。
 *
 * <p>与 {@code auction_signup}（报名参拍）是两件事：提醒只通知，不产生竞买资格。
 * {@code auction_time} 记录订阅时的开拍时间，场次改期后要重新推送，避免同一场次永久去重。
 */
@Data
@TableName("sys_auction_reminder")
public class AuctionReminder {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long listingId;

    private LocalDateTime auctionTime;

    private Integer notified;

    private LocalDateTime notifiedAt;

    private LocalDateTime createdAt;
}
