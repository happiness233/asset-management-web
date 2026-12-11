package com.asset.module.portal.dto;

import com.asset.module.portal.entity.Asset;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;

/**
 * 资产视图（前端 {@code AssetVO}）。
 *
 * <p>两条展示规则在这里落地，而不是交给页面：
 * <ul>
 *   <li><b>权属人脱敏</b>：前台只露姓氏（如「张**」）。产权人姓名是个人信息，
 *       大厅面向所有人可见，不能明文铺开；</li>
 *   <li><b>产权证号、内部备注根本不出现在 VO 里</b>——不是靠前端不显示。</li>
 * </ul>
 */
public record AssetVO(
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
        /** 权属证明材料：**只在后台 VO 里返回**，前台大厅不暴露（避免把产权证明公开给所有人） */
        List<String> ownershipDocs,
        String description,
        String status
) {

    public static AssetVO from(Asset a, ObjectMapper json) {
        return new AssetVO(
                a.getId(),
                a.getAssetCode(),
                a.getName(),
                a.getCategory(),
                a.getRegion(),
                a.getProvinceCode(),
                a.getCityCode(),
                a.getDistrictCode(),
                a.getRegionPath(),
                a.getAddress(),
                a.getArea(),
                a.getFloorInfo(),
                a.getYearBuilt(),
                a.getOrientation(),
                a.getStructure(),
                maskOwner(a.getOwnerName()),
                // 没有封面图时用第一张图兜底，卡片与详情页就不用各写一套判断
                firstNonBlank(a.getCoverUrl(), firstImage(a, json)),
                parseImages(a.getImages(), json),
                null,
                a.getDescription(),
                a.getStatus()
        );
    }

    /**
     * 后台视角：多返回权属材料。
     *
     * <p>材料存在 {@code asset.attachments}（JSON 数组）。前台 {@link #from} 永远不填这一项——
     * 产权证、裁定书这类东西公开给所有访客看，等于把业主信息和证号送给爬虫。
     */
    public static AssetVO fromAdmin(Asset a, ObjectMapper json) {
        AssetVO base = from(a, json);
        // 只读账号（演示用）不下发权属证明材料：这是审核材料，不是资产展示字段。
        // 在 VO 构造处统一收口，审核列表、详情、法拍关联等所有后台路径一并生效。
        com.asset.security.AdminPrincipal actor = com.asset.security.AuthContext.get();
        boolean noDocs = actor != null && actor.readOnly();
        return new AssetVO(base.id(), base.assetCode(), base.name(), base.category(), base.region(),
                base.provinceCode(), base.cityCode(), base.districtCode(), base.regionPath(),
                base.address(), base.area(), base.floorInfo(), base.yearBuilt(), base.orientation(),
                base.structure(), base.ownerName(), base.coverUrl(), base.images(),
                noDocs ? java.util.List.of() : parseImages(a.getAttachments(), json),
                base.description(), base.status());
    }

    /** 张** / 某某单位：只保留首字，长度 1 时直接返回 */
    private static String maskOwner(String ownerName) {
        if (ownerName == null || ownerName.isBlank()) return null;
        String name = ownerName.trim();
        if (name.length() == 1) return name;
        return name.charAt(0) + "**";
    }

    private static List<String> parseImages(String raw, ObjectMapper json) {
        if (raw == null || raw.isBlank()) return List.of();
        try {
            return json.readValue(raw, new TypeReference<List<String>>() { });
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String firstImage(Asset a, ObjectMapper json) {
        List<String> images = parseImages(a.getImages(), json);
        return images.isEmpty() ? null : images.get(0);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return null;
    }
}
