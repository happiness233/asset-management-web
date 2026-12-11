package com.asset.module.portal.dto;

import java.math.BigDecimal;

/**
 * 资产大厅查询条件（对应前端 {@code ListingQuery}）。
 *
 * <p>全部字段可空，缺省即"不限"。{@code page} / {@code size} 由服务端夹取范围，
 * 不接受前端传入任意大的 size——一次拉 10 万条既慢又容易被当成爬虫入口。
 */
public record ListingQuery(
        String publishType,
        String category,
        String region,
        String provinceCode,
        String cityCode,
        String districtCode,
        String keyword,
        BigDecimal priceMin,
        BigDecimal priceMax,
        /** latest / priceAsc / priceDesc / hot */
        String sort,
        Integer page,
        Integer size,
        /** 指定状态（后台用）；为空时按大厅口径只返回 PUBLISHED / LOCKED / DEALT */
        String status
) {
}
