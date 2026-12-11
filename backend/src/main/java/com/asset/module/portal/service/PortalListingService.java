package com.asset.module.portal.service;

import com.asset.common.api.PageData;
import com.asset.common.exception.BusinessException;
import com.asset.module.lock.service.LockService;
import com.asset.module.portal.dto.AssetVO;
import com.asset.module.portal.dto.ListingQuery;
import com.asset.module.portal.dto.ListingVO;
import com.asset.module.portal.entity.Asset;
import com.asset.module.portal.entity.Listing;
import com.asset.module.portal.mapper.AssetMapper;
import com.asset.module.portal.mapper.ListingMapper;
import com.asset.module.feature.service.FeatureCatalog;
import com.asset.module.feature.service.FeatureSwitchService;
import org.springframework.jdbc.core.JdbcTemplate;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 资产大厅（前台只读）。
 *
 * <p>三条实现要点：
 * <ol>
 *   <li><b>只返回对外可见状态</b>：PUBLISHED / LOCKED / DEALT。草稿、待审核、已驳回、
 *       已下架一律不出现——状态过滤放在服务端，前端传 {@code status} 也只在这个集合内生效；</li>
 *   <li><b>价格按发布形式分轴</b>：出售看 {@code price}（万元）、招商看 {@code rent_price}（元/月）、
 *       法拍看 {@code start_price}。不指定发布形式时，价格条件写成三条 OR 分支，
 *       各类型各自比较——绝不把「元/月」和「万元」放进同一根数值轴；</li>
 *   <li><b>筛选资产属性要先落到 asset 表</b>：分类、地区、关键词都描述资产而不是某次发布，
 *       先查出 asset id 再用 {@code asset_id IN (...)} 收敛，避免多表 JOIN 里写一堆
 *       重复条件又难以索引。</li>
 * </ol>
 */
@Service
public class PortalListingService {

    private static final Logger log = LoggerFactory.getLogger(PortalListingService.class);

    /** 平台运营账号：发布主体为空或等于它，都算平台自营 */
    private static final Long PLATFORM_ACCOUNT_ID = 1L;

    /** 大厅可见状态：已成交与已锁定也要出现，否则用户会以为资产"消失了" */
    private static final Set<String> PUBLIC_STATUS = Set.of("PUBLISHED", "LOCKED", "DEALT");

    private static final int DEFAULT_SIZE = 9;
    private static final int MAX_SIZE = 50;

    private final ListingMapper listingMapper;
    private final AssetMapper assetMapper;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbc;
    private final LockService lockService;
    /** 发布形式开关：出售/招商可以单独停，停用后列表与推荐里不再出现 */
    private final FeatureSwitchService features;

    public PortalListingService(ListingMapper listingMapper,
                                AssetMapper assetMapper,
                                ObjectMapper objectMapper,
                                JdbcTemplate jdbc,
                                LockService lockService,
                                FeatureSwitchService features) {
        this.listingMapper = listingMapper;
        this.assetMapper = assetMapper;
        this.objectMapper = objectMapper;
        this.jdbc = jdbc;
        this.lockService = lockService;
        this.features = features;
    }

    /**
     * 被单独停用的发布形式。
     *
     * <p>「出售 / 招商」没有独立接口（都是 `/portal/listings` 加 publishType），
     * 拦截器管不到它们，只能在查询层把结果排除。**详情不拦**：
     * 收藏、外链、历史记录还能打开，避免"昨天还能看的资产今天突然 404"。
     * 父级「资产专区」停用时走的是接口拦截，整块 423，不会走到这里。
     */
    private List<String> hiddenPublishTypes() {
        List<String> hidden = new ArrayList<>();
        if (FeatureCatalog.OFF.equals(features.effectiveState("PORTAL_SALE"))) hidden.add("SALE");
        if (FeatureCatalog.OFF.equals(features.effectiveState("PORTAL_INVEST"))) hidden.add("INVEST");
        return hidden;
    }

    // ------------------------------------------------------------------
    //  列表
    // ------------------------------------------------------------------

    public PageData<ListingVO> list(ListingQuery query) {
        int page = query.page() == null || query.page() < 1 ? 1 : query.page();
        int size = query.size() == null || query.size() < 1
                ? DEFAULT_SIZE : Math.min(query.size(), MAX_SIZE);

        LambdaQueryWrapper<Listing> wrapper = Wrappers.lambdaQuery();

        // 1) 状态：前端指定的状态必须落在可见集合内，否则按默认口径
        if (query.status() != null && PUBLIC_STATUS.contains(query.status())) {
            wrapper.eq(Listing::getStatus, query.status());
        } else {
            wrapper.in(Listing::getStatus, PUBLIC_STATUS);
        }

        // 2) 发布形式
        if (notBlank(query.publishType())) {
            wrapper.eq(Listing::getPublishType, query.publishType());
        } else if (FeatureCatalog.OFF.equals(features.effectiveState("PORTAL_HALL"))) {
            // 「资产大厅」= 无筛选的"全部"视图：它被停用时，这个视图暂停，
            // 但出售/招商（带 publishType）仍然可用——两者是兄弟开关，不是父子。
            return PageData.empty(page, size);
        }
        // 2.1) 该形式被后台单独停用：即便前端点名要它，结果也应为空（而不是偷偷返回）
        List<String> hiddenTypes = hiddenPublishTypes();
        if (!hiddenTypes.isEmpty()) {
            wrapper.notIn(Listing::getPublishType, hiddenTypes);
        }

        // 3) 资产属性：分类 / 地区
        boolean assetFiltered = false;
        LambdaQueryWrapper<Asset> assetWrapper = Wrappers.lambdaQuery();
        if (notBlank(query.category())) {
            assetWrapper.eq(Asset::getCategory, query.category());
            assetFiltered = true;
        }
        if (notBlank(query.districtCode())) {
            assetWrapper.eq(Asset::getDistrictCode, query.districtCode());
            assetFiltered = true;
        } else if (notBlank(query.cityCode())) {
            assetWrapper.eq(Asset::getCityCode, query.cityCode());
            assetFiltered = true;
        } else if (notBlank(query.provinceCode())) {
            assetWrapper.eq(Asset::getProvinceCode, query.provinceCode());
            assetFiltered = true;
        } else if (notBlank(query.region())) {
            assetWrapper.eq(Asset::getRegion, query.region());
            assetFiltered = true;
        }
        if (assetFiltered) {
            List<Long> assetIds = idsOf(assetWrapper);
            if (assetIds.isEmpty()) {
                return PageData.empty(page, size);
            }
            wrapper.in(Listing::getAssetId, assetIds);
        }

        // 4) 关键词：标题命中，或资产名称 / 地址 / 地区名 / 编号命中
        if (notBlank(query.keyword())) {
            String keyword = query.keyword().trim();
            LambdaQueryWrapper<Asset> kwAsset = Wrappers.<Asset>lambdaQuery()
                    .select(Asset::getId)
                    .and(x -> x.like(Asset::getName, keyword)
                            .or().like(Asset::getAddress, keyword)
                            .or().like(Asset::getRegionPath, keyword)
                            .or().like(Asset::getAssetCode, keyword));
            List<Long> keywordAssetIds = idsOf(kwAsset);
            wrapper.and(x -> {
                x.like(Listing::getTitle, keyword);
                if (!keywordAssetIds.isEmpty()) {
                    x.or().in(Listing::getAssetId, keywordAssetIds);
                }
            });
        }

        // 5) 价格：按发布形式各用各的列
        applyPriceFilter(wrapper, query);

        Long total = listingMapper.selectCount(wrapper);
        if (total == null || total == 0) {
            return PageData.empty(page, size);
        }

        wrapper.last(orderBy(query.sort()) + " LIMIT " + size + " OFFSET " + (long) (page - 1) * size);
        List<Listing> rows = listingMapper.selectList(wrapper);
        return PageData.of(toVOList(rows), total, page, size);
    }

    // ------------------------------------------------------------------
    //  详情
    // ------------------------------------------------------------------

    /**
     * 按发布 ID 批量取卡片：我的关注 / 浏览记录 / 开拍提醒列表共用。
     *
     * <p>仍然只放大厅可见状态——收藏过的标的被下架、进回收站后，
     * 不能再从「我的关注」这个后门把不可对外的数据捞出来。
     */
    public List<ListingVO> byIds(java.util.Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        List<Long> distinct = ids.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) return List.of();
        List<Listing> rows = listingMapper.selectList(Wrappers.<Listing>lambdaQuery()
                .in(Listing::getId, distinct)
                .in(Listing::getStatus, PUBLIC_STATUS)
                .orderByDesc(Listing::getPublishedAt));
        return toVOList(rows);
    }

    /**
     * 发布详情。
     *
     * <p>浏览量 +1 用 {@code view_count = view_count + 1} 的 SQL 自增，
     * 不用"先读再写"——并发下后者会丢计数。
     */
    public ListingVO detail(Long id) {
        Listing listing = id == null ? null : listingMapper.selectById(id);
        if (listing == null || !PUBLIC_STATUS.contains(listing.getStatus())) {
            throw BusinessException.notFound("资产不存在或已下架");
        }
        // 锁定已过期但还没人清理时，用户不该看到一个"永远被占着"的资产。
        // 这里做一次幂等释放再重读：详情页是判断"能不能联系"的唯一入口，必须准。
        if ("LOCKED".equals(listing.getStatus()) && listing.getLockExpiresAt() != null
                && listing.getLockExpiresAt().isBefore(LocalDateTime.now())) {
            lockService.expireAll();
            listing = listingMapper.selectById(id);
            if (listing == null || !PUBLIC_STATUS.contains(listing.getStatus())) {
                throw BusinessException.notFound("资产不存在或已下架");
            }
        }
        listingMapper.update(null, Wrappers.<Listing>lambdaUpdate()
                .eq(Listing::getId, id)
                .setSql("view_count = view_count + 1"));
        listing.setViewCount((listing.getViewCount() == null ? 0 : listing.getViewCount()) + 1);

        Asset asset = assetMapper.selectById(listing.getAssetId());
        OwnerInfo owner = ownerInfos(List.of(listing)).get(listing.getOwnerAccountId());
        String ownerKind = ownerKindOf(listing, owner);
        return ListingVO.from(listing, asset == null ? null : AssetVO.from(asset, objectMapper),
                ownerKind, ownerNameOf(ownerKind, owner));
    }

    // ------------------------------------------------------------------
    //  相关推荐
    // ------------------------------------------------------------------

    /**
     * 同类 / 同地区的其他在售发布。
     *
     * <p>限制在同一发布形式内推荐：把法拍混进"出售"里推荐，会让用户点进去
     * 看到完全不同的交易规则（保证金、报名窗口），属于误导。
     */
    public List<ListingVO> related(Long id, int size) {
        int limit = Math.min(Math.max(size, 1), 12);
        Listing current = id == null ? null : listingMapper.selectById(id);
        if (current == null) return List.of();

        Asset currentAsset = assetMapper.selectById(current.getAssetId());
        LambdaQueryWrapper<Asset> assetWrapper = Wrappers.<Asset>lambdaQuery().select(Asset::getId);
        if (currentAsset != null) {
            String category = currentAsset.getCategory();
            String region = currentAsset.getRegion();
            if (category != null || region != null) {
                assetWrapper.and(x -> x.eq(category != null, Asset::getCategory, category)
                        .or(region != null, y -> y.eq(Asset::getRegion, region)));
            }
        }
        List<Long> assetIds = idsOf(assetWrapper);

        LambdaQueryWrapper<Listing> wrapper = Wrappers.<Listing>lambdaQuery()
                .eq(Listing::getPublishType, current.getPublishType())
                .eq(Listing::getStatus, "PUBLISHED")
                .ne(Listing::getId, id);
        if (!assetIds.isEmpty()) {
            wrapper.in(Listing::getAssetId, assetIds);
        }
        wrapper.orderByDesc(Listing::getPublishedAt).last("LIMIT " + limit);
        return toVOList(listingMapper.selectList(wrapper));
    }

    // ------------------------------------------------------------------
    //  首页：数据概览 / 精选推荐
    // ------------------------------------------------------------------

    /**
     * 首页数据概览（只统计对外可见的资产）。
     *
     * <p>口径说明：`total` 只算 {@code PUBLISHED / LOCKED}——已成交（DEALT）不再算"在售"，
     * 否则首页永远显示一个只增不减的假繁荣数字。`leadCount` 是累计意向数（全部线索）。
     */
    public Map<String, Object> overview() {
        Set<String> live = Set.of("PUBLISHED", "LOCKED");
        long sale = countByType(live, "SALE");
        long invest = countByType(live, "INVEST");
        long foreclosure = countByType(live, "FORECLOSURE");
        // 「在售/在招」只算大厅口径（出售 + 招商）：法拍单列，否则首页总数会与资产大厅条数对不上
        long total = sale + invest;

        // 面积按资产累加：一条发布可能对应同一资产的多次挂牌，但 asset 只建一次，不会重复算
        List<Listing> liveRows = listingMapper.selectList(Wrappers.<Listing>lambdaQuery()
                .select(Listing::getAssetId)
                .in(Listing::getStatus, live)
                .ne(Listing::getPublishType, "FORECLOSURE"));
        List<Long> assetIds = liveRows.stream().map(Listing::getAssetId)
                .filter(java.util.Objects::nonNull).distinct().toList();
        java.math.BigDecimal area = java.math.BigDecimal.ZERO;
        if (!assetIds.isEmpty()) {
            for (Asset asset : assetMapper.selectBatchIds(assetIds)) {
                if (asset.getArea() != null) area = area.add(asset.getArea());
            }
        }

        Long leads = jdbc.queryForObject("SELECT COUNT(*) FROM `lead` WHERE deleted = 0", Long.class);

        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("total", total);
        result.put("sale", sale);
        result.put("invest", invest);
        result.put("foreclosure", foreclosure);
        result.put("area", area);
        result.put("leadCount", leads == null ? 0 : leads);
        return result;
    }

    private long countByType(Set<String> statuses, String publishType) {
        return listingMapper.selectCount(Wrappers.<Listing>lambdaQuery()
                .in(Listing::getStatus, statuses)
                .eq(Listing::getPublishType, publishType));
    }

    /** 首页精选：置顶优先，其次浏览量、发布时间 */
    public List<ListingVO> recommend(int size) {
        int limit = size < 1 ? 6 : Math.min(size, 12);
        List<String> hiddenTypes = hiddenPublishTypes();
        List<Listing> rows = listingMapper.selectList(Wrappers.<Listing>lambdaQuery()
                .in(Listing::getStatus, PUBLIC_STATUS)
                // 首页推荐同样要尊重「出售 / 招商」的停用，否则首页还在推、列表里点进去却没有
                .notIn(!hiddenTypes.isEmpty(), Listing::getPublishType, hiddenTypes)
                .orderByDesc(Listing::getIsTop)
                .orderByDesc(Listing::getViewCount)
                .orderByDesc(Listing::getPublishedAt)
                .last("LIMIT " + limit));
        return toVOList(rows);
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    /**
     * 价格区间。
     *
     * <p>不指定发布形式时展开成三条 OR 分支（出售比较 price、招商比较 rent_price、
     * 法拍比较 start_price），每种形式只和**同单位**的值比较。
     *
     * <p>区间端点单独用 {@code >=} / {@code <=} 而不是 {@code BETWEEN}：
     * 只填下限时 {@code BETWEEN 500 AND null} 会返回空集，用户会以为"没有符合条件的资产"。
     */
    private void applyPriceFilter(LambdaQueryWrapper<Listing> wrapper, ListingQuery query) {
        BigDecimal min = query.priceMin();
        BigDecimal max = query.priceMax();
        if (min == null && max == null) return;

        String type = query.publishType();
        if ("INVEST".equals(type)) {
            range(wrapper, Listing::getRentPrice, min, max);
        } else if ("FORECLOSURE".equals(type)) {
            range(wrapper, Listing::getStartPrice, min, max);
        } else if ("SALE".equals(type)) {
            range(wrapper, Listing::getPrice, min, max);
        } else {
            wrapper.and(x -> x
                    .or(y -> {
                        y.eq(Listing::getPublishType, "SALE");
                        range(y, Listing::getPrice, min, max);
                    })
                    .or(y -> {
                        y.eq(Listing::getPublishType, "INVEST");
                        range(y, Listing::getRentPrice, min, max);
                    })
                    .or(y -> {
                        y.eq(Listing::getPublishType, "FORECLOSURE");
                        range(y, Listing::getStartPrice, min, max);
                    }));
        }
    }

    private void range(LambdaQueryWrapper<Listing> wrapper,
                       com.baomidou.mybatisplus.core.toolkit.support.SFunction<Listing, ?> column,
                       BigDecimal min, BigDecimal max) {
        if (min != null) wrapper.ge(column, min);
        if (max != null) wrapper.le(column, max);
    }

    /** 排序：置顶永远优先，其次按调用方要求 */
    private String orderBy(String sort) {
        String base = " ORDER BY is_top DESC, ";
        String normalized = sort == null ? "latest" : sort;
        return base + switch (normalized) {
            // 混合发布形式时用"挂牌价"（售价→租金→起拍价）近似排序；
            // 单个发布形式 Tab 下三种写法等价，结果准确
            case "priceAsc" -> "COALESCE(price, rent_price, start_price) ASC, id DESC";
            case "priceDesc" -> "COALESCE(price, rent_price, start_price) DESC, id DESC";
            case "hot" -> "view_count DESC, lead_count DESC, id DESC";
            default -> "published_at DESC, id DESC";
        };
    }

    private List<Long> idsOf(LambdaQueryWrapper<Asset> wrapper) {
        List<Asset> rows = assetMapper.selectList(wrapper);
        List<Long> ids = new ArrayList<>(rows.size());
        for (Asset row : rows) {
            ids.add(row.getId());
        }
        return ids;
    }

    /** 批量取资产再按发布顺序拼装，避免 N+1 查询 */
    private List<ListingVO> toVOList(List<Listing> rows) {
        if (rows.isEmpty()) return List.of();

        List<Long> assetIds = rows.stream()
                .map(Listing::getAssetId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, Asset> assetMap = new LinkedHashMap<>();
        if (!assetIds.isEmpty()) {
            for (Asset asset : assetMapper.selectBatchIds(assetIds)) {
                assetMap.put(asset.getId(), asset);
            }
        }

        List<ListingVO> result = new ArrayList<>(rows.size());
        Map<Long, OwnerInfo> owners = ownerInfos(rows);
        for (Listing row : rows) {
            Asset asset = assetMap.get(row.getAssetId());
            OwnerInfo owner = owners.get(row.getOwnerAccountId());
            String ownerKind = ownerKindOf(row, owner);
            String ownerName = ownerNameOf(ownerKind, owner);
            if (asset == null) {
                // 资产被删但发布还在：仍然返回这张卡片（名称退回标题），
                // 否则 total 说 6 条、list 却是 0 条，用户会以为列表坏了。
                // 真正的脏数据修复交给后台「回收站」，展示层只做降级不隐藏。
                log.warn("发布 {} 关联的资产 {} 不存在或已删除，卡片降级展示", row.getId(), row.getAssetId());
                result.add(ListingVO.from(row, fallbackAsset(row), ownerKind, ownerName));
                continue;
            }
            result.add(ListingVO.from(row, AssetVO.from(asset, objectMapper), ownerKind, ownerName));
        }
        return result;
    }

    /** 发布主体：kind + 展示名，都只用于卡片标识 */
    private record OwnerInfo(String kind, String name) {}

    /**
     * 批量取发布账号的展示文案，避免 N+1。
     *
     * <p>只查 `user_type / company / nickname` 三个字段，且**只在企业时把公司名下发**；
     * 个人账号统一显示「个人」，不把昵称摆到公网卡片上。
     */
    private Map<Long, OwnerInfo> ownerInfos(List<Listing> rows) {
        List<Long> ids = rows.stream()
                .map(Listing::getOwnerAccountId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, OwnerInfo> map = new LinkedHashMap<>();
        if (ids.isEmpty()) return map;
        String in = ids.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT id, user_type, company FROM sys_user WHERE id IN (" + in + ")")) {
            Long id = ((Number) r.get("id")).longValue();
            String type = r.get("user_type") == null ? null : String.valueOf(r.get("user_type"));
            String company = r.get("company") == null ? null : String.valueOf(r.get("company"));
            if ("ENTERPRISE".equals(type)) {
                map.put(id, new OwnerInfo("ENTERPRISE", notBlank(company) ? company : "企业"));
            } else {
                map.put(id, new OwnerInfo("USER", "个人"));
            }
        }
        return map;
    }

    private String ownerKindOf(Listing l, OwnerInfo owner) {
        if ("CONSIGNMENT".equals(l.getPublishSource())) return "CONSIGNMENT";
        Long id = l.getOwnerAccountId();
        if (id == null || PLATFORM_ACCOUNT_ID.equals(id)) return "PLATFORM";
        return owner == null ? "USER" : owner.kind();
    }

    private String ownerNameOf(String kind, OwnerInfo owner) {
        return switch (kind) {
            case "PLATFORM" -> "平台运营";
            case "CONSIGNMENT" -> "受托处置";
            default -> owner == null ? "个人" : owner.name();
        };
    }

    /** 资产缺失时的占位信息：只保证前端不会因为读不到字段而白屏 */
    private AssetVO fallbackAsset(Listing row) {
        return new AssetVO(row.getAssetId(), null, row.getTitle(), null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, List.of(), null, null, "OFFLINE");
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
