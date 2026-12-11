package com.asset.module.consign.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 个人委托处置单（表 asset_consignment）。
 *
 * <p>和「企业自助发布」不是一回事：个人**不能自己生成 listing**，
 * 只能先申请、平台受理、补齐权属材料、核验通过后由平台生成发布。
 */
@Data
@TableName("asset_consignment")
public class Consignment {
    private Long id;
    private String consignNo;
    private Long userId;
    private String ownerName;
    private String idCardMasked;
    /** SALE / INVEST */
    private String type;
    private String title;
    private String assetCode;
    private String category;
    private String regionPath;
    private String address;
    private BigDecimal area;
    private BigDecimal expectedPrice;
    private BigDecimal expectedRent;
    /** JSON 数组字符串 */
    private String ownershipDocs;
    private String authorizationDoc;
    private Integer hasCoOwner;
    private String coOwnerConsent;
    private LocalDateTime consignStart;
    private LocalDateTime consignEnd;
    private String status;
    private Long listingId;
    private String reviewRemark;
    private Long reviewerId;
    private LocalDateTime reviewedAt;
    private LocalDateTime acceptedAt;
    private String applyRemark;
    private LocalDateTime submittedAt;
    private LocalDateTime publishedAt;
    private LocalDateTime withdrawnAt;
    private String remark;
    private Integer deleted;
    private LocalDateTime deletedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
