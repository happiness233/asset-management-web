package com.asset.module.portal.dto;

import com.asset.module.portal.entity.Listing;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 后台发布视图（前端 {@code ListingVO} 在后台语境下的完整形态）。
 *
 * <p>为什么不复用前台 {@link ListingVO}：后台要多看审核备注、下架原因、发布主体、
 * 回收站标记与权属材料。把这些字段并进前台 VO，等于给匿名接口多开了几个口子——
 * **同一个实体两个出口**是这类越权最省事的防线。
 */
public record AdminListingVO(
        Long id,
        String publishType,
        String title,
        String summary,
        BigDecimal price,
        String priceUnit,
        boolean negotiable,
        BigDecimal rentPrice,
        String rentUnit,
        String leaseTerm,
        String investCondition,
        BigDecimal startPrice,
        BigDecimal deposit,
        LocalDateTime signupStart,
        LocalDateTime signupEnd,
        LocalDateTime auctionTime,
        String courtName,
        String caseNo,
        String entrustNo,
        String announcementSource,
        String status,
        Integer viewCount,
        Integer leadCount,
        @JsonProperty("isTop") boolean top,
        LocalDateTime publishedAt,
        // ---- 审核 ----
        String reviewStatus,
        String reviewRemark,
        LocalDateTime submittedReviewAt,
        // ---- 成交 / 下架 ----
        LocalDateTime dealtAt,
        String dealRemark,
        String offlineReason,
        LocalDateTime offlineAt,
        // ---- 发布主体 ----
        Long ownerAccountId,
        String ownerAccountName,
        String publishSource,
        /** PLATFORM / ENTERPRISE / CONSIGNMENT / USER，由服务端判定，前端不再靠账号列表猜 */
        String ownerKind,
        Long consignmentId,
        // ---- 回收站 ----
        boolean deleted,
        LocalDateTime deletedAt,
        String deleteReason,
        AssetVO asset
) {

    public static AdminListingVO from(Listing l, String ownerName, String ownerKind, AssetVO asset) {
        return new AdminListingVO(
                l.getId(),
                l.getPublishType(),
                l.getTitle(),
                l.getSummary(),
                l.getPrice(),
                l.getPriceUnit(),
                l.getNegotiable() != null && l.getNegotiable() == 1,
                l.getRentPrice(),
                l.getRentUnit(),
                l.getLeaseTerm(),
                l.getInvestCondition(),
                l.getStartPrice(),
                l.getDeposit(),
                l.getSignupStart(),
                l.getSignupEnd(),
                l.getAuctionTime(),
                l.getCourtName(),
                l.getCaseNo(),
                l.getEntrustNo(),
                l.getAnnouncementSource(),
                l.getStatus(),
                l.getViewCount(),
                l.getLeadCount(),
                l.getIsTop() != null && l.getIsTop() == 1,
                l.getPublishedAt(),
                l.getReviewStatus(),
                l.getReviewRemark(),
                l.getSubmittedReviewAt(),
                l.getDealtAt(),
                l.getDealRemark(),
                l.getOfflineReason(),
                l.getOfflineAt(),
                l.getOwnerAccountId(),
                ownerName,
                l.getPublishSource(),
                ownerKind,
                l.getConsignmentId(),
                l.getDeleted() != null && l.getDeleted() == 1,
                l.getDeletedAt(),
                l.getDeleteReason(),
                asset
        );
    }
}
