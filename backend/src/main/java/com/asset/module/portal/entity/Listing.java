package com.asset.module.portal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 发布（表 {@code listing}）：同一份资产的一次「对外露出」。
 *
 * <p>三种发布形式的字段是**分轴**的，不能混着用：
 * <ul>
 *   <li>SALE 出售：{@code price}（万元）</li>
 *   <li>INVEST 招商：{@code rentPrice}（元/月）</li>
 *   <li>FORECLOSURE 法拍：{@code startPrice}（起拍价，万元）</li>
 * </ul>
 * 价格筛选与排序必须按发布形式选对应的列——把「元/月」和「万元」放进同一根数值轴，
 * 用户看到的"价格从低到高"就是错的（docs/07 已写明）。
 */
@Data
@TableName("listing")
public class Listing {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long assetId;

    /** SALE / INVEST / FORECLOSURE */
    private String publishType;

    private String title;

    private String summary;

    /** 售价（万元）或招商月租金 */
    private BigDecimal price;

    private String priceUnit;

    /** 1 面议 / 0 定价 */
    private Integer negotiable;

    /** 招商租金 */
    private BigDecimal rentPrice;

    private String rentUnit;

    private String leaseTerm;

    private String investCondition;

    /** 法拍起拍价（万元） */
    private BigDecimal startPrice;

    private BigDecimal deposit;

    private LocalDateTime signupStart;

    private LocalDateTime signupEnd;

    private LocalDateTime auctionTime;

    private String courtName;

    private String caseNo;

    /** 法拍辅助服务依据 */
    private String entrustNo;

    private String announcementSource;

    /** DRAFT / PENDING_REVIEW / PUBLISHED / REJECTED / OFFLINE / CLOSED / LOCKED / DEALT */
    private String status;

    private LocalDateTime publishedAt;

    private LocalDateTime closedAt;

    private Integer viewCount;

    /** 意向数（冗余统计） */
    private Integer leadCount;

    private Integer isTop;

    private Integer sortNo;

    /** NONE / PENDING / APPROVED / REJECTED */
    private String reviewStatus;

    private String reviewRemark;

    private Long reviewerId;

    private LocalDateTime reviewedAt;

    private LocalDateTime submittedReviewAt;

    /** 发布主体账号 ID */
    private Long ownerAccountId;

    /** SELF 自行发布 / CONSIGNMENT 平台受托发布 */
    private String publishSource;

    private Long consignmentId;

    private LocalDateTime dealtAt;

    private String dealSource;

    /** 下架原因（status=OFFLINE 必填，需告知发布主体） */
    private String offlineReason;

    private LocalDateTime offlineAt;

    private String dealRemark;

    /** 抢先锁定（先到先得） */
    private Long lockedByUserId;

    private LocalDateTime lockedAt;

    private LocalDateTime lockExpiresAt;

    private Long createdBy;

    /** 最近一次督促提交审核时间：24 小时内不重复催办 */
    private LocalDateTime lastReviewReminderAt;

    @TableLogic
    private Integer deleted;

    private LocalDateTime deletedAt;

    private String deleteReason;

    private Long deletedBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
