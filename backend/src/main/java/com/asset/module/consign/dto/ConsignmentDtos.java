package com.asset.module.consign.dto;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 个人委托的请求与视图对象 */
public final class ConsignmentDtos {

    private ConsignmentDtos() {}

    /** 委托表单：申请阶段只要求基础信息，材料可后补 */
    public record ConsignmentForm(
            String type,
            String title,
            String assetCode,
            String category,
            String regionPath,
            String address,
            BigDecimal area,
            BigDecimal expectedPrice,
            BigDecimal expectedRent,
            List<String> ownershipDocs,
            String authorizationDoc,
            Boolean hasCoOwner,
            String coOwnerConsent,
            String consignStart,
            String consignEnd,
            String remark,
            // 前端表单的兼容字段；服务端不使用，仅接收以免反序列化报错
            Long userId,
            String region,
            String provinceCode,
            String cityCode,
            String districtCode
    ) {}

    /** 编辑动作：SAVE 仅保存 / SUBMIT 补齐材料送审 / REAPPLY 重新申请 */
    public record UpdateRequest(ConsignmentForm form, String action) {}

    public record DecisionRequest(Boolean approved, String remark) {}

    /** 与前端 ConsignmentVO 一一对应 */
    public record ConsignmentVO(
            Long id,
            String consignNo,
            Long userId,
            String ownerName,
            String idCardMasked,
            String type,
            String title,
            String assetCode,
            String category,
            String regionPath,
            String address,
            BigDecimal area,
            BigDecimal expectedPrice,
            BigDecimal expectedRent,
            List<String> ownershipDocs,
            String authorizationDoc,
            boolean hasCoOwner,
            String coOwnerConsent,
            LocalDateTime consignStart,
            LocalDateTime consignEnd,
            String status,
            Long listingId,
            String reviewRemark,
            String reviewer,
            LocalDateTime reviewedAt,
            LocalDateTime acceptedAt,
            String applyRemark,
            LocalDateTime withdrawnAt,
            LocalDateTime deletedAt,
            LocalDateTime submittedAt,
            LocalDateTime publishedAt,
            LocalDateTime createdAt,
            String remark
    ) {}

    public static List<String> parseDocs(String json, ObjectMapper mapper) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return mapper.readValue(json, mapper.getTypeFactory()
                    .constructCollectionType(List.class, String.class));
        } catch (Exception e) {
            return List.of();
        }
    }
}
