package com.asset.module.lead.dto;

import com.asset.module.lead.entity.Lead;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 线索视图（前端 {@code LeadVO}）。
 *
 * <p>手机号脱敏分两种口径，**由服务端决定**而不是让页面自己截：
 * <ul>
 *   <li>后台列表：{@code 138****0000}，一屏几十条不能全是明文；</li>
 *   <li>单条详情：完整号码，运营要打电话，且这是"打开某一条"的动作，
 *       配合审计日志可追溯。</li>
 * </ul>
 */
public record LeadVO(
        Long id,
        String leadNo,
        Long userId,
        Long listingId,
        String listingTitle,
        String publishType,
        String leadType,
        String contactName,
        String contactPhone,
        String company,
        BigDecimal intentPrice,
        String remark,
        String status,
        String handlerName,
        LocalDateTime createdAt,
        List<FollowVO> follows
) {

    /** 跟进记录（只读展示） */
    public record FollowVO(String content, String followType, String operatorName, LocalDateTime createdAt) {
    }

    public static LeadVO from(Lead lead, String listingTitle, String publishType,
                              List<FollowVO> follows, boolean maskPhone) {
        return new LeadVO(
                lead.getId(),
                lead.getLeadNo(),
                lead.getUserId(),
                lead.getListingId(),
                listingTitle,
                publishType,
                lead.getLeadType(),
                lead.getContactName(),
                maskPhone ? mask(lead.getContactPhone()) : lead.getContactPhone(),
                lead.getCompany(),
                lead.getIntentPrice(),
                lead.getRemark(),
                lead.getStatus(),
                lead.getHandlerName(),
                lead.getCreatedAt(),
                follows
        );
    }

    /** 138****0000：保留前 3 后 4，长度不足时整体打码 */
    public static String mask(String phone) {
        if (phone == null || phone.length() < 7) return "***";
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
