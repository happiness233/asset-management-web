package com.asset.module.lead.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 标的线索聚合卡片（前端 {@code LeadGroupVO}）。
 *
 * <p>计数的口径必须和前端一致，否则运营会看到"卡片 3 条、点进去 5 条"：
 * <ul>
 *   <li>{@code totalAll}：该标的全部线索数（不受筛选影响）；</li>
 *   <li>{@code total / pending / following / valid / deal}：**当前筛选条件下**的条数；</li>
 *   <li>卡片只在「至少有 1 条命中」的标的里出现；</li>
 *   <li>已删除线索一律不计。</li>
 * </ul>
 */
public record LeadGroupVO(
        Long listingId,
        String listingTitle,
        String publishType,
        String coverUrl,
        String categoryLabel,
        BigDecimal area,
        String regionText,
        String address,
        String priceText,
        String listingStatus,
        boolean listingDeleted,
        LocalDateTime dealtAt,
        String dealRemark,
        String ownerName,
        long total,
        long totalAll,
        long pending,
        long following,
        long valid,
        long deal,
        LocalDateTime latestAt,
        LeadVO latestLead
) {
}
