package com.asset.module.lead.dto;

/**
 * 后台线索**行列表**查询（对应前端 {@code LeadQuery}）。
 *
 * <p>与 {@link LeadGroupQuery} 的区别：这里是"一条线索一行"，用于表格视图与
 * 单个标的的明细页；分组视图是"一个标的一张卡"。
 */
public record LeadQuery(
        /** 指定标的时返回该标的全部线索，不再分页 */
        Long listingId,
        String keyword,
        String status,
        String leadType,
        String publishType,
        /** latest / oldest / price */
        String sort,
        Integer page,
        Integer size
) {
}
