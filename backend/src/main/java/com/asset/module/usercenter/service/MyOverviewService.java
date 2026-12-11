package com.asset.module.usercenter.service;

import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.lead.dto.LeadVO;
import com.asset.module.lead.service.LeadService;
import com.asset.module.portal.dto.AssetVO;
import com.asset.module.portal.entity.Asset;
import com.asset.module.portal.entity.Listing;
import com.asset.module.portal.mapper.AssetMapper;
import com.asset.module.portal.mapper.ListingMapper;
import com.asset.module.usercenter.dto.MyDtos;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 个人中心概览 + 「意向资产」聚合。
 *
 * <p>概览的双口径不能省：{@code leadCount} 是提交记录数，{@code leadAssetCount}
 * 是去重资产数，页面「意向资产」按后者展示。所有统计都按 token 归属过滤，
 * 且历史/关注/未读数与各自列表查询同源，避免角标和列表对不上。
 */
@Service
public class MyOverviewService {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> ACTIVE = Set.of("NEW", "FOLLOWING", "VALID");
    private static final Map<String, Integer> STATE_RANK = Map.of(
            "ACTIVE", 0, "DEAL", 1, "SOLD", 2, "CANCELLED", 3, "INVALID", 4);
    private static final Map<String, String> CATEGORY_LABELS = Map.ofEntries(
            Map.entry("RESIDENTIAL", "住宅"), Map.entry("SHOP", "商铺"),
            Map.entry("OFFICE", "写字楼"), Map.entry("FACTORY", "厂房/仓库"),
            Map.entry("LAND", "土地"), Map.entry("PARKING", "车位"),
            Map.entry("EQUITY", "股权/债权"), Map.entry("OTHER", "其他"));
    private static final Map<String, String> REGION_LABELS = Map.ofEntries(
            Map.entry("BEIJING", "北京市"), Map.entry("SHANGHAI", "上海市"),
            Map.entry("GUANGZHOU", "广州市"), Map.entry("SHENZHEN", "深圳市"),
            Map.entry("HANGZHOU", "杭州市"), Map.entry("NANJING", "南京市"),
            Map.entry("CHENGDU", "成都市"), Map.entry("WUHAN", "武汉市"),
            Map.entry("XIAN", "西安市"), Map.entry("OTHER", "其他地区"));

    private final JdbcTemplate jdbc;
    private final SysUserMapper userMapper;
    private final ListingMapper listingMapper;
    private final AssetMapper assetMapper;
    private final ObjectMapper objectMapper;
    private final LeadService leadService;
    private final MyCollectionService collectionService;
    private final MyMessageService messageService;
    private final MyReminderService reminderService;

    public MyOverviewService(JdbcTemplate jdbc,
                             SysUserMapper userMapper,
                             ListingMapper listingMapper,
                             AssetMapper assetMapper,
                             ObjectMapper objectMapper,
                             LeadService leadService,
                             MyCollectionService collectionService,
                             MyMessageService messageService,
                             MyReminderService reminderService) {
        this.jdbc = jdbc;
        this.userMapper = userMapper;
        this.listingMapper = listingMapper;
        this.assetMapper = assetMapper;
        this.objectMapper = objectMapper;
        this.leadService = leadService;
        this.collectionService = collectionService;
        this.messageService = messageService;
        this.reminderService = reminderService;
    }

    /** 一次拉齐概览数字与 6 个同步读函数所需的缓存数据 */
    public MyDtos.MyStateVO state(Long userId) {
        SysUser user = userMapper.selectById(userId);
        List<Long> favoriteIds = collectionService.favoriteIds(userId);
        int favoriteCount = collectionService.favorites(userId).size();

        return new MyDtos.MyStateVO(
                favoriteIds,
                countMap("SELECT listing_id, COUNT(*) FROM sys_favorite WHERE listing_id IS NOT NULL"
                        + " GROUP BY listing_id"),
                countMap("SELECT listing_id, COUNT(*) FROM `lead` WHERE deleted = 0"
                        + " AND status NOT IN ('INVALID','CANCELLED') GROUP BY listing_id"),
                countMap("SELECT listing_id, COUNT(*) FROM `lead` WHERE deleted = 0 AND user_id = ?"
                        + " GROUP BY listing_id", userId),
                reminderService.ids(userId),
                favoriteCount,
                collectionService.historyCount(userId),
                (int) messageService.unread(userId),
                count("SELECT COUNT(*) FROM `lead` WHERE deleted = 0 AND user_id = ?", userId),
                count("SELECT COUNT(DISTINCT listing_id) FROM `lead` WHERE deleted = 0 AND user_id = ?", userId),
                count("SELECT COUNT(*) FROM listing WHERE deleted = 0 AND owner_account_id = ?", userId),
                count("SELECT COUNT(*) FROM listing WHERE deleted = 0 AND owner_account_id = ?"
                        + " AND status = 'PUBLISHED'", userId),
                count("SELECT COUNT(*) FROM listing WHERE deleted = 0 AND owner_account_id = ?"
                        + " AND status = 'PENDING_REVIEW'", userId),
                user == null || user.getIdentityStatus() == null ? "NONE" : user.getIdentityStatus(),
                user == null || user.getEnterpriseStatus() == null ? "NONE" : user.getEnterpriseStatus()
        );
    }

    /** 我的意向：按 listingId 聚合 */
    public List<MyDtos.MyLeadGroupVO> leadGroups(Long userId) {
        List<LeadVO> mine = leadService.myLeads(userId);
        Map<Long, List<LeadVO>> byListing = new LinkedHashMap<>();
        for (LeadVO lead : mine) {
            if (lead.listingId() == null) continue;
            byListing.computeIfAbsent(lead.listingId(), k -> new ArrayList<>()).add(lead);
        }
        if (byListing.isEmpty()) return List.of();

        Map<Long, Listing> listingMap = new HashMap<>();
        for (Listing l : listingMapper.selectByIdsIncludingDeleted(new ArrayList<>(byListing.keySet()))) {
            listingMap.put(l.getId(), l);
        }
        Map<Long, Asset> assetMap = new HashMap<>();
        List<Long> assetIds = listingMap.values().stream().map(Listing::getAssetId)
                .filter(java.util.Objects::nonNull).distinct().toList();
        if (!assetIds.isEmpty()) {
            for (Asset a : assetMapper.selectBatchIds(assetIds)) assetMap.put(a.getId(), a);
        }

        List<MyDtos.MyLeadGroupVO> groups = new ArrayList<>(byListing.size());
        for (Map.Entry<Long, List<LeadVO>> entry : byListing.entrySet()) {
            List<LeadVO> leads = new ArrayList<>(entry.getValue());
            leads.sort(Comparator.comparing(LeadVO::createdAt,
                    Comparator.nullsLast(Comparator.reverseOrder())));
            Listing listing = listingMap.get(entry.getKey());
            Asset asset = listing == null ? null : assetMap.get(listing.getAssetId());

            LeadVO activeLead = leads.stream().filter(l -> ACTIVE.contains(l.status())).findFirst().orElse(null);
            int dealCount = (int) leads.stream().filter(l -> "DEAL".equals(l.status())).count();
            int closedCount = (int) leads.stream().filter(l -> "CLOSED".equals(l.status())).count();
            String state;
            if (activeLead != null) state = "ACTIVE";
            else if (dealCount > 0) state = "DEAL";
            else if (closedCount > 0) state = "SOLD";
            else state = "CANCELLED";

            AssetVO assetVO = asset == null ? null : AssetVO.from(asset, objectMapper);
            String latestAt = leads.isEmpty() || leads.get(0).createdAt() == null
                    ? "" : leads.get(0).createdAt().format(FMT);
            groups.add(new MyDtos.MyLeadGroupVO(
                    entry.getKey(),
                    listing == null ? (leads.get(0).listingTitle() == null
                            ? "资产 #" + entry.getKey() : leads.get(0).listingTitle()) : listing.getTitle(),
                    listing == null ? (leads.get(0).publishType() == null
                            ? "SALE" : leads.get(0).publishType()) : listing.getPublishType(),
                    assetVO == null ? null : assetVO.coverUrl(),
                    asset == null ? null : CATEGORY_LABELS.get(asset.getCategory()),
                    asset == null ? null : asset.getArea(),
                    regionText(asset),
                    priceText(listing),
                    listing == null ? null : listing.getStatus(),
                    listing != null && listing.getDeleted() != null && listing.getDeleted() == 1,
                    leads,
                    activeLead,
                    state,
                    latestAt,
                    leads.size(),
                    dealCount,
                    closedCount));
        }
        groups.sort(Comparator
                .comparingInt((MyDtos.MyLeadGroupVO g) -> STATE_RANK.getOrDefault(g.state(), 9))
                .thenComparing(MyDtos.MyLeadGroupVO::latestAt, Comparator.reverseOrder()));
        return groups;
    }

    /** 与前端 formatPrice 同口径：出售万元 / 招商租金 / 法拍起拍价，绝不混轴 */
    private String priceText(Listing l) {
        if (l == null) return null;
        String type = l.getPublishType() == null ? "SALE" : l.getPublishType();
        boolean negotiable = l.getNegotiable() != null && l.getNegotiable() == 1;
        if ("SALE".equals(type)) {
            return negotiable || l.getPrice() == null ? "价格面议" : num(l.getPrice()) + " 万元";
        }
        if ("INVEST".equals(type)) {
            if (negotiable && l.getRentPrice() == null) return "条件面议";
            return l.getRentPrice() == null ? "条件面议"
                    : num(l.getRentPrice()) + " " + (l.getRentUnit() == null ? "" : l.getRentUnit());
        }
        return l.getStartPrice() == null ? "价格待定" : "起拍价 " + num(l.getStartPrice()) + " 万元";
    }

    private String regionText(Asset asset) {
        if (asset == null) return null;
        if (asset.getRegionPath() != null && !asset.getRegionPath().isBlank()) return asset.getRegionPath();
        return asset.getRegion() == null ? "-" : REGION_LABELS.getOrDefault(asset.getRegion(), "-");
    }

    private static String num(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    /** 两列聚合查询：第一列作 key（字符串化），第二列作计数 */
    private Map<String, Integer> countMap(String sql, Object... args) {
        Map<String, Integer> result = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(sql, args)) {
            Iterator<Object> it = row.values().iterator();
            Object key = it.hasNext() ? it.next() : null;
            Object value = it.hasNext() ? it.next() : null;
            if (key == null || value == null) continue;
            result.put(String.valueOf(key), ((Number) value).intValue());
        }
        return result;
    }
}
