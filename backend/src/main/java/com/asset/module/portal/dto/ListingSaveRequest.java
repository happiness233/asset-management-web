package com.asset.module.portal.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 保存资产 / 发布（后台发布弹窗提交的结构）。
 *
 * <p>资产与发布是两张表：资产是"这份东西是什么"（名称、面积、地址、材料），
 * 发布是"这次怎么卖"（售价 / 租金 / 起拍价、上下架状态）。
 * 一次提交同时写两张表，但**资产只建一次**——改价、下架、重新上架都不该产生新资产。
 *
 * <p>日期用字符串接收而不是 {@code LocalDateTime}：前端空值会传 {@code ""}，
 * 直接绑定日期类型会在参数校验阶段报 400，用户只看到"参数不合法"。
 */
public record ListingSaveRequest(
        Long id,

        /** 发布主体：null / 1 = 平台运营自行发布；其它 = 企业或委托（需审核） */
        Long ownerAccountId,

        String publishType,
        String title,
        String summary,

        BigDecimal price,
        String priceUnit,
        Boolean negotiable,
        BigDecimal rentPrice,
        String rentUnit,
        String leaseTerm,
        String investCondition,
        BigDecimal startPrice,
        BigDecimal deposit,

        String signupStart,
        String signupEnd,
        String auctionTime,
        String courtName,
        String caseNo,
        String entrustNo,
        String announcementSource,

        String status,

        AssetInput asset
) {

    /** 资产部分 */
    public record AssetInput(
            Long id,
            String assetCode,
            String name,
            String category,
            String region,
            String provinceCode,
            String cityCode,
            String districtCode,
            String regionPath,
            String address,
            BigDecimal area,
            String floorInfo,
            Integer yearBuilt,
            String orientation,
            String structure,
            String ownerName,
            String coverUrl,
            List<String> images,
            /** 权属证明材料，落 {@code asset.attachments} */
            List<String> ownershipDocs,
            String description,
            String status
    ) {
    }
}
