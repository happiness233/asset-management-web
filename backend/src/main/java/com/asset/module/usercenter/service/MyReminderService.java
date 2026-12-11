package com.asset.module.usercenter.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.portal.dto.ListingVO;
import com.asset.module.portal.entity.Listing;
import com.asset.module.portal.mapper.ListingMapper;
import com.asset.module.portal.service.PortalListingService;
import com.asset.module.usercenter.dto.MyDtos;
import com.asset.module.usercenter.entity.AuctionReminder;
import com.asset.module.usercenter.mapper.AuctionReminderMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 法拍开拍提醒订阅。
 *
 * <p>与报名参拍（auction_signup）完全分开：这里只发站内信，不产生竞买资格，
 * 也**绝不**改动 listing 状态、不写 lead。推送按 {@code (user_id, listing_id, auction_time)}
 * 幂等：场次改期后重新计时，同一场次不会重复轰炸。
 *
 * <p>没有定时任务：订阅时和用户进入应用时各调一次 {@link #dispatch}，
 * 满足可执行规格；调度器按文档登记后续补充。
 */
@Service
public class MyReminderService {

    /** 提前提醒窗口（小时） */
    private static final int LEAD_HOURS = 3 * 24;

    private final AuctionReminderMapper mapper;
    private final ListingMapper listingMapper;
    private final PortalListingService portalListingService;
    private final MyMessageService messageService;

    public MyReminderService(AuctionReminderMapper mapper,
                             ListingMapper listingMapper,
                             PortalListingService portalListingService,
                             MyMessageService messageService) {
        this.mapper = mapper;
        this.listingMapper = listingMapper;
        this.portalListingService = portalListingService;
        this.messageService = messageService;
    }

    public List<Long> ids(Long userId) {
        List<AuctionReminder> rows = mapper.selectList(Wrappers.<AuctionReminder>lambdaQuery()
                .eq(AuctionReminder::getUserId, userId)
                .orderByDesc(AuctionReminder::getId));
        List<Long> ids = new ArrayList<>(rows.size());
        for (AuctionReminder row : rows) ids.add(row.getListingId());
        return ids;
    }

    public List<ListingVO> listings(Long userId) {
        return portalListingService.byIds(ids(userId)).stream()
                .filter(l -> "FORECLOSURE".equals(l.publishType()))
                .toList();
    }

    @Transactional
    public MyDtos.ReminderResult toggle(Long userId, Long listingId, boolean enabled) {
        Listing listing = listingId == null ? null : listingMapper.selectById(listingId);
        if (listing == null || !"FORECLOSURE".equals(listing.getPublishType())) {
            throw BusinessException.badRequest("仅法拍场次可设置开拍提醒");
        }
        AuctionReminder existing = mapper.selectOne(Wrappers.<AuctionReminder>lambdaQuery()
                .eq(AuctionReminder::getUserId, userId)
                .eq(AuctionReminder::getListingId, listingId));
        if (!enabled) {
            if (existing != null) mapper.deleteById(existing.getId());
            return new MyDtos.ReminderResult(false);
        }
        if (existing == null) {
            AuctionReminder row = new AuctionReminder();
            row.setUserId(userId);
            row.setListingId(listingId);
            row.setAuctionTime(listing.getAuctionTime());
            row.setNotified(0);
            row.setCreatedAt(LocalDateTime.now());
            mapper.insert(row);
        } else {
            mapper.update(null, Wrappers.<AuctionReminder>lambdaUpdate()
                    .eq(AuctionReminder::getId, existing.getId())
                    .eq(AuctionReminder::getUserId, userId)
                    .set(AuctionReminder::getAuctionTime, listing.getAuctionTime())
                    .set(AuctionReminder::getNotified, 0)
                    .set(AuctionReminder::getNotifiedAt, null));
        }
        // 订阅时已进入提醒窗口就立即推一条，与页面提示一致
        dispatch(userId);
        return new MyDtos.ReminderResult(true);
    }

    /**
     * 全局补推（定时任务用）：把所有订阅者窗口内未推送的提醒一次性补完。
     *
     * <p>只挑「未推送 + 有开拍时间」的订阅者，避免每轮全表扫用户。
     * 单条推送仍走 {@link #dispatch}，幂等口径完全一致（改期重计时、同一场次只推一次）。
     */
    @Transactional
    public int dispatchAll() {
        List<Long> userIds = mapper.selectList(Wrappers.<AuctionReminder>lambdaQuery()
                        .select(AuctionReminder::getUserId)
                        .eq(AuctionReminder::getNotified, 0)
                        .isNotNull(AuctionReminder::getAuctionTime))
                .stream()
                .map(AuctionReminder::getUserId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        int total = 0;
        for (Long userId : userIds) {
            total += dispatch(userId);
        }
        return total;
    }

    /** 惰性推送：把窗口内、尚未推送的订阅写成站内信并打标 */
    @Transactional
    public int dispatch(Long userId) {
        LocalDateTime now = LocalDateTime.now();
        List<AuctionReminder> rows = mapper.selectList(Wrappers.<AuctionReminder>lambdaQuery()
                .eq(AuctionReminder::getUserId, userId)
                .eq(AuctionReminder::getNotified, 0)
                .isNotNull(AuctionReminder::getAuctionTime)
                .between(AuctionReminder::getAuctionTime, now, now.plusHours(LEAD_HOURS)));
        int sent = 0;
        for (AuctionReminder sub : rows) {
            Listing listing = listingMapper.selectById(sub.getListingId());
            if (listing == null || !"FORECLOSURE".equals(listing.getPublishType())) continue;

            // 法院改期：订阅记录跟着改，本轮不推旧窗口的消息
            if (listing.getAuctionTime() != null && !listing.getAuctionTime().equals(sub.getAuctionTime())) {
                mapper.update(null, Wrappers.<AuctionReminder>lambdaUpdate()
                        .eq(AuctionReminder::getId, sub.getId())
                        .set(AuctionReminder::getAuctionTime, listing.getAuctionTime())
                        .set(AuctionReminder::getNotified, 0));
                continue;
            }
            long hours = Duration.between(now, sub.getAuctionTime()).toHours();
            if (hours < 0 || hours > LEAD_HOURS) continue;
            String hourText = hours < 1 ? "不到 1 小时" : hours + " 小时";
            messageService.push(userId, "AUCTION", "法拍场次开拍提醒",
                    "你关注的「" + listing.getTitle() + "」将于 " + hourText + "后开拍，请及时确认竞买资格与保证金安排。",
                    "/listings/" + listing.getId());
            mapper.update(null, Wrappers.<AuctionReminder>lambdaUpdate()
                    .eq(AuctionReminder::getId, sub.getId())
                    .eq(AuctionReminder::getUserId, userId)
                    .set(AuctionReminder::getNotified, 1)
                    .set(AuctionReminder::getNotifiedAt, now));
            sent += 1;
        }
        return sent;
    }
}
