package com.asset.module.portal.dto;

import com.asset.module.portal.entity.Listing;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 发布视图（前端 {@code ListingVO}）。
 *
 * <p>只对外暴露用户需要判断「要不要留资」的字段；审核备注、内部成交备注、
 * 逻辑删除原因等后台字段不出现在这里——所有对外接口共用同一个 VO，
 * 才能保证"同一份数据不会因为换个接口就多露一点"。
 */
public record ListingVO(
        Long id,
        String publishType,
        String title,
        String summary,
        /** 出售售价 / 招商月租金（与 listing.price 同义，按 publishType 解读） */
        BigDecimal price,
        String priceUnit,
        boolean negotiable,
        BigDecimal rentPrice,
        String rentUnit,
        String leaseTerm,
        String investCondition,
        /** 法拍起拍价 */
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
        /**
         * 是否置顶。
         *
         * <p>显式指定 JSON 名为 {@code isTop}：record 的 boolean 组件在某些 Jackson 版本里
         * 会被当成 JavaBean 的 {@code isXxx} getter 而序列化成 {@code top}，
         * 前端字段是 {@code isTop}，名字一漂移"置顶"就永远不生效且不会报错。
         */
        @JsonProperty("isTop") boolean top,
        LocalDateTime publishedAt,
        LocalDateTime dealtAt,
        // ---- 抢先锁定：其他用户需要看到"已被锁定"，锁定人需要看到自己的保留期限 ----
        Long lockedByUserId,
        LocalDateTime lockedAt,
        LocalDateTime lockExpiresAt,
        Long ownerAccountId,
        String publishSource,
        /**
         * 发布主体：PLATFORM / ENTERPRISE / CONSIGNMENT / USER。
         *
         * <p>前台只下发"谁在发"的安全文案（平台自营 / 企业名 / 个人委托），
         * **不下发账号 ID、昵称、手机号**——卡片要标明主体，但不需要把账号信息摆到公网。
         */
        String ownerKind,
        String ownerName,
        Long consignmentId,
        AssetVO asset
) {

    public static ListingVO from(Listing l, AssetVO asset, String ownerKind, String ownerName) {
        return new ListingVO(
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
                l.getDealtAt(),
                l.getLockedByUserId(),
                l.getLockedAt(),
                l.getLockExpiresAt(),
                l.getOwnerAccountId(),
                l.getPublishSource(),
                ownerKind,
                ownerName,
                l.getConsignmentId(),
                asset
        );
    }
}
