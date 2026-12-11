package com.asset.module.lead.dto;

/**
 * 后台线索聚合查询（对应前端 {@code LeadGroupQuery}）。
 *
 * <p>注意分页单位是**标的**而不是线索：一张卡片 = 一个发布。
 * 筛选项作用在线索上，只有"至少有 1 条命中线索"的标的才会出现。
 */
public record LeadGroupQuery(
        String keyword,
        String status,
        String leadType,
        String publishType,
        Boolean onlyPending,
        /** pending 待跟进多优先 / latest 最近优先 / leads 线索多优先 */
        String sort,
        Integer page,
        Integer size
) {
}
