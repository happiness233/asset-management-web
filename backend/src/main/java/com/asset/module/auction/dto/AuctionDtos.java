package com.asset.module.auction.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 法拍请求与视图对象（字段名对齐前端 AuctionSessionView / AuctionSignup / AuctionResult） */
public final class AuctionDtos {
    private AuctionDtos() {}

    public record SessionVO(
            Long id,
            Long listingId,
            String title,
            Integer round,
            BigDecimal startPrice,
            BigDecimal deposit,
            BigDecimal evaluationPrice,
            BigDecimal bidIncrement,
            LocalDateTime signupStart,
            LocalDateTime signupEnd,
            LocalDateTime auctionTime,
            String courtName,
            String caseNo,
            String announcementUrl,
            String entrustNo,
            String announcementSource,
            String rulingUrl,
            String status,
            LocalDateTime createdAt,
            Boolean deleted,
            LocalDateTime deletedAt,
            String deleteReason,
            String coverUrl,
            long signupCount,
            boolean canSignup,
            ResultVO result,
            java.util.List<HistoryVO> history
    ) {}

    /** 同一标的（listing）的历史轮次摘要，用于详情页展示流拍/成交轨迹 */
    public record HistoryVO(
            Long sessionId,
            Integer round,
            String outcome,
            BigDecimal dealPrice,
            LocalDateTime auctionTime,
            LocalDateTime confirmedAt
    ) {}

    public record ResultVO(
            Long sessionId,
            String outcome,
            BigDecimal dealPrice,
            Long buyerSignupId,
            String rulingUrl,
            String confirmedBy,
            LocalDateTime confirmedAt
    ) {}

    public record SignupVO(
            Long id,
            String signupNo,
            Long sessionId,
            Long listingId,
            Long userId,
            String realName,
            String phone,
            String idCardMasked,
            String company,
            boolean depositPaid,
            String bidderNo,
            String signupStatus,
            String reviewRemark,
            String reviewer,
            String preCheckBy,
            LocalDateTime reviewedAt,
            String remark,
            LocalDateTime createdAt
    ) {}

    /** 前台报名表单：userId 不从请求体取 */
    public record SignupForm(
            Long sessionId,
            String realName,
            String phone,
            String idCard,
            String company,
            String remark
    ) {}

    public record DecisionRequest(Boolean approved, String remark) {}

    public record ResultRequest(String outcome, BigDecimal dealPrice,
                                Long buyerSignupId, String rulingUrl) {}
}
