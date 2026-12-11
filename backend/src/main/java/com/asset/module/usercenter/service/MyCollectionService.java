package com.asset.module.usercenter.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.portal.dto.AssetVO;
import com.asset.module.portal.dto.ListingVO;
import com.asset.module.portal.entity.Asset;
import com.asset.module.portal.entity.Listing;
import com.asset.module.portal.mapper.AssetMapper;
import com.asset.module.portal.mapper.ListingMapper;
import com.asset.module.portal.service.PortalListingService;
import com.asset.module.usercenter.dto.MyDtos;
import com.asset.module.usercenter.entity.Favorite;
import com.asset.module.usercenter.entity.ViewHistory;
import com.asset.module.usercenter.mapper.FavoriteMapper;
import com.asset.module.usercenter.mapper.ViewHistoryMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 我的关注与浏览记录。
 *
 * <p>三条口径：
 * <ol>
 *   <li>归属只认 token，接口不接受 userId；</li>
 *   <li>列表与计数同源——都只算大厅可见（PUBLISHED / LOCKED / DEALT）且未删除的发布，
 *       否则「角标 9 条、点进去 5 条」；</li>
 *   <li>同一账号同一发布只留最近一次浏览，上限 30 条。</li>
 * </ol>
 */
@Service
public class MyCollectionService {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> VISIBLE = Set.of("PUBLISHED", "LOCKED", "DEALT");
    private static final int HISTORY_LIMIT = 30;

    private final FavoriteMapper favoriteMapper;
    private final ViewHistoryMapper historyMapper;
    private final ListingMapper listingMapper;
    private final AssetMapper assetMapper;
    private final PortalListingService portalListingService;
    private final ObjectMapper objectMapper;

    public MyCollectionService(FavoriteMapper favoriteMapper,
                               ViewHistoryMapper historyMapper,
                               ListingMapper listingMapper,
                               AssetMapper assetMapper,
                               PortalListingService portalListingService,
                               ObjectMapper objectMapper) {
        this.favoriteMapper = favoriteMapper;
        this.historyMapper = historyMapper;
        this.listingMapper = listingMapper;
        this.assetMapper = assetMapper;
        this.portalListingService = portalListingService;
        this.objectMapper = objectMapper;
    }

    // ------------------------------------------------------------------
    //  我的关注
    // ------------------------------------------------------------------

    public List<ListingVO> favorites(Long userId) {
        return portalListingService.byIds(favoriteIds(userId));
    }

    public List<Long> favoriteIds(Long userId) {
        List<Favorite> rows = favoriteMapper.selectList(Wrappers.<Favorite>lambdaQuery()
                .eq(Favorite::getUserId, userId)
                .orderByDesc(Favorite::getId));
        Set<Long> ids = new LinkedHashSet<>();
        for (Favorite row : rows) {
            if (row.getListingId() != null) ids.add(row.getListingId());
        }
        return new ArrayList<>(ids);
    }

    @Transactional
    public MyDtos.FavoriteResult toggle(Long userId, Long listingId) {
        Listing listing = listingId == null ? null : listingMapper.selectById(listingId);
        if (listing == null || !VISIBLE.contains(listing.getStatus())) {
            throw BusinessException.badRequest("该资产当前不可收藏");
        }

        Favorite byListing = favoriteMapper.selectOne(Wrappers.<Favorite>lambdaQuery()
                .eq(Favorite::getUserId, userId)
                .eq(Favorite::getListingId, listingId));
        if (byListing != null) {
            favoriteMapper.deleteById(byListing.getId());
            return new MyDtos.FavoriteResult(false, favorites(userId).size());
        }

        // 表唯一键是 (user_id, asset_id)：同一资产换了一次发布时，改指向新发布而不是插重复行
        Favorite byAsset = listing.getAssetId() == null ? null : favoriteMapper.selectOne(
                Wrappers.<Favorite>lambdaQuery()
                        .eq(Favorite::getUserId, userId)
                        .eq(Favorite::getAssetId, listing.getAssetId()));
        if (byAsset != null) {
            favoriteMapper.update(null, Wrappers.<Favorite>lambdaUpdate()
                    .eq(Favorite::getId, byAsset.getId())
                    .set(Favorite::getListingId, listingId)
                    .set(Favorite::getCreatedAt, LocalDateTime.now()));
        } else {
            Favorite row = new Favorite();
            row.setUserId(userId);
            row.setAssetId(listing.getAssetId());
            row.setListingId(listingId);
            row.setCreatedAt(LocalDateTime.now());
            favoriteMapper.insert(row);
        }
        return new MyDtos.FavoriteResult(true, favorites(userId).size());
    }

    // ------------------------------------------------------------------
    //  浏览记录
    // ------------------------------------------------------------------

    public List<MyDtos.HistoryVO> history(Long userId) {
        List<ViewHistory> rows = historyMapper.selectList(Wrappers.<ViewHistory>lambdaQuery()
                .eq(ViewHistory::getUserId, userId)
                .orderByDesc(ViewHistory::getViewedAt)
                .last("LIMIT " + HISTORY_LIMIT));
        if (rows.isEmpty()) return List.of();

        Map<Long, Listing> listingMap = new HashMap<>();
        List<Long> listingIds = rows.stream().map(ViewHistory::getListingId).distinct().toList();
        for (Listing l : listingMapper.selectBatchIds(listingIds)) {
            listingMap.put(l.getId(), l);
        }
        Map<Long, Asset> assetMap = new HashMap<>();
        List<Long> assetIds = listingMap.values().stream().map(Listing::getAssetId)
                .filter(java.util.Objects::nonNull).distinct().toList();
        if (!assetIds.isEmpty()) {
            for (Asset a : assetMapper.selectBatchIds(assetIds)) {
                assetMap.put(a.getId(), a);
            }
        }

        List<MyDtos.HistoryVO> result = new ArrayList<>(rows.size());
        for (ViewHistory row : rows) {
            Listing listing = listingMap.get(row.getListingId());
            // 标的进了回收站 / 被删除：不出现在浏览记录里
            if (listing == null || !VISIBLE.contains(listing.getStatus())) continue;
            Asset asset = assetMap.get(listing.getAssetId());
            String cover = asset == null ? null : AssetVO.from(asset, objectMapper).coverUrl();
            result.add(new MyDtos.HistoryVO(
                    row.getListingId(),
                    listing.getTitle(),
                    listing.getPublishType(),
                    cover,
                    row.getViewedAt() == null ? "" : row.getViewedAt().format(FMT)));
        }
        return result;
    }

    public int historyCount(Long userId) {
        return history(userId).size();
    }

    /** 详情页 fire-and-forget 调用；同一资产只更新 viewed_at */
    public void record(Long userId, Long listingId) {
        Listing listing = listingId == null ? null : listingMapper.selectById(listingId);
        if (listing == null) return;
        LocalDateTime now = LocalDateTime.now();
        ViewHistory existing = historyMapper.selectOne(Wrappers.<ViewHistory>lambdaQuery()
                .eq(ViewHistory::getUserId, userId)
                .eq(ViewHistory::getListingId, listingId));
        if (existing != null) {
            historyMapper.update(null, Wrappers.<ViewHistory>lambdaUpdate()
                    .eq(ViewHistory::getId, existing.getId())
                    .eq(ViewHistory::getUserId, userId)
                    .set(ViewHistory::getViewedAt, now));
            return;
        }
        ViewHistory row = new ViewHistory();
        row.setUserId(userId);
        row.setListingId(listingId);
        row.setAssetId(listing.getAssetId());
        row.setViewedAt(now);
        historyMapper.insert(row);
    }

    public void clear(Long userId) {
        historyMapper.delete(Wrappers.<ViewHistory>lambdaQuery().eq(ViewHistory::getUserId, userId));
    }

    public void delete(Long userId, Long listingId) {
        historyMapper.delete(Wrappers.<ViewHistory>lambdaQuery()
                .eq(ViewHistory::getUserId, userId)
                .eq(ViewHistory::getListingId, listingId));
    }
}
