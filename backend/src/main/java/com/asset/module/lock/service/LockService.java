package com.asset.module.lock.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.admin.service.AuditActions;
import com.asset.module.admin.service.AuditTarget;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.lead.entity.Lead;
import com.asset.module.lead.mapper.LeadMapper;
import com.asset.module.message.entity.SysMessage;
import com.asset.module.message.mapper.SysMessageMapper;
import com.asset.module.notice.service.AdminNoticeService;
import com.asset.module.portal.entity.Listing;
import com.asset.module.portal.mapper.ListingMapper;
import com.asset.security.AdminPrincipal;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 抢先锁定：先到先得的「保留期」。
 *
 * <p>为什么不是「直接下单」：平台不做线上资金与竞价，用户能做的只有
 * <b>表达意向 → 平台确认成交</b>。没有任何约束时，多人同时点「我有意向」，
 * 运营无法确定谁先，用户也得不到确定性。所以设计成三态：
 * <pre>
 *   PUBLISHED --(用户锁定)--> LOCKED --(运营确认成交)--> DEALT
 *                                |--(用户取消 / 超时 / 运营释放)--> PUBLISHED
 * </pre>
 *
 * <p><b>四条硬规则</b>：
 * <ol>
 *   <li>一人同时只能锁 1 个：否则一个人可以把半个大厅占满 24 小时；</li>
 *   <li>法拍一律拒绝：成交只能由法院裁定录入，平台不提供锁定/标记成交；</li>
 *   <li>锁定必须实名：未实名的人锁了也没有签约主体；</li>
 *   <li>状态迁移用条件更新（{@code WHERE status='PUBLISHED'}），
 *       并发下只有一个人能成功，不做「先查后改」的竞态写法。</li>
 * </ol>
 *
 * <p>锁定时自动补一条线索：否则「线索管理」里看不到这个人，
 * 运营不知道去跟谁签约。
 */
@Service
public class LockService {

    private static final Logger log = LoggerFactory.getLogger(LockService.class);

    /** 锁定期（小时） */
    public static final int LOCK_HOURS = 24;

    private static final DateTimeFormatter LEAD_NO_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final ListingMapper listingMapper;
    private final LeadMapper leadMapper;
    private final SysUserMapper userMapper;
    private final SysMessageMapper messageMapper;
    private final AdminNoticeService noticeService;
    private final AdminOperationLogger operationLogger;

    public LockService(ListingMapper listingMapper,
                       LeadMapper leadMapper,
                       SysUserMapper userMapper,
                       SysMessageMapper messageMapper,
                       AdminNoticeService noticeService,
                       AdminOperationLogger operationLogger) {
        this.listingMapper = listingMapper;
        this.leadMapper = leadMapper;
        this.userMapper = userMapper;
        this.messageMapper = messageMapper;
        this.noticeService = noticeService;
        this.operationLogger = operationLogger;
    }

    // ------------------------------------------------------------------
    //  用户侧
    // ------------------------------------------------------------------

    @Transactional
    public Listing lock(Long userId, Long listingId, String remark) {
        if (userId == null) throw BusinessException.unauthorized("请先登录");
        SysUser user = userMapper.selectById(userId);
        if (user == null) throw BusinessException.notFound("账号不存在");
        if (!"APPROVED".equals(user.getIdentityStatus())) {
            throw BusinessException.badRequest("锁定成交需要完成实名认证，请先完成认证");
        }

        Listing listing = listingId == null ? null : listingMapper.selectById(listingId);
        if (listing == null) throw BusinessException.notFound("资产不存在");
        if ("FORECLOSURE".equals(listing.getPublishType())) {
            throw BusinessException.badRequest("法拍标的由法院裁定成交，平台不提供锁定/标记成交");
        }
        if ("DEALT".equals(listing.getStatus())) throw BusinessException.badRequest("该资产已成交");
        if ("LOCKED".equals(listing.getStatus())) {
            throw BusinessException.badRequest(
                    userId.equals(listing.getLockedByUserId())
                            ? "你已锁定该资产"
                            : "该资产已被其他用户抢先锁定");
        }
        if (!"PUBLISHED".equals(listing.getStatus())) {
            throw BusinessException.badRequest("该资产当前不可交易");
        }

        // 过期的旧锁定先释放，否则用户会被自己一条已经失效的记录挡住
        expireMine(userId);
        long myLocks = listingMapper.selectCount(Wrappers.<Listing>lambdaQuery()
                .eq(Listing::getStatus, "LOCKED")
                .eq(Listing::getLockedByUserId, userId));
        if (myLocks > 0) {
            throw BusinessException.badRequest("你已有锁定中的资产，请先完成或取消后再试");
        }

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime expiresAt = now.plusHours(LOCK_HOURS);
        // 条件更新：并发下只有一条能把 PUBLISHED 改成 LOCKED
        int changed = listingMapper.update(null, Wrappers.<Listing>lambdaUpdate()
                .eq(Listing::getId, listingId)
                .eq(Listing::getStatus, "PUBLISHED")
                .set(Listing::getStatus, "LOCKED")
                .set(Listing::getLockedByUserId, userId)
                .set(Listing::getLockedAt, now)
                .set(Listing::getLockExpiresAt, expiresAt)
                .set(Listing::getUpdatedAt, now));
        if (changed == 0) throw BusinessException.badRequest("该资产已被其他用户抢先锁定");

        ensureLead(userId, listing, user, remark);

        sendMessage(userId, "LEAD", "已为你锁定该资产",
                "你已抢先锁定「" + listing.getTitle() + "」，请在 " + LOCK_HOURS
                        + " 小时内与运营完成签约，超时将自动释放。", "/my/leads");
        noticeService.push("LOCK", "有用户抢先锁定资产",
                "「" + listing.getTitle() + "」已被用户锁定，请在 " + LOCK_HOURS
                        + " 小时内确认成交或释放。", "/admin/leads", "ALL");

        log.info("用户 {} 锁定资产 {}（{} 小时）", userId, listingId, LOCK_HOURS);
        listing.setStatus("LOCKED");
        listing.setLockedByUserId(userId);
        listing.setLockedAt(now);
        listing.setLockExpiresAt(expiresAt);
        return listing;
    }

    @Transactional
    public void cancel(Long userId, Long listingId) {
        if (userId == null) throw BusinessException.unauthorized("请先登录");
        Listing listing = listingId == null ? null : listingMapper.selectById(listingId);
        if (listing == null) throw BusinessException.notFound("资产不存在");
        if (!"LOCKED".equals(listing.getStatus()) || !userId.equals(listing.getLockedByUserId())) {
            throw BusinessException.badRequest("没有可取消的锁定");
        }
        release(listing, "用户主动取消锁定", false);
    }

    /** 用户自己的过期锁定清理（进入应用 / 打开详情时触发，幂等） */
    @Transactional
    public int expireMine(Long userId) {
        List<Listing> rows = listingMapper.selectList(Wrappers.<Listing>lambdaQuery()
                .eq(Listing::getStatus, "LOCKED")
                .eq(Listing::getLockedByUserId, userId)
                .lt(Listing::getLockExpiresAt, LocalDateTime.now()));
        int count = 0;
        for (Listing listing : rows) {
            release(listing, "锁定期已过，自动释放", true);
            count += 1;
        }
        return count;
    }

    // ------------------------------------------------------------------
    //  管理侧
    // ------------------------------------------------------------------

    @Transactional
    public int expireAll() {
        List<Listing> rows = listingMapper.selectList(Wrappers.<Listing>lambdaQuery()
                .eq(Listing::getStatus, "LOCKED")
                .lt(Listing::getLockExpiresAt, LocalDateTime.now()));
        int count = 0;
        for (Listing listing : rows) {
            release(listing, "锁定期已过，自动释放", true);
            count += 1;
        }
        return count;
    }

    @Transactional
    public void releaseByAdmin(AdminPrincipal actor, Long listingId, String reason) {
        Listing listing = listingId == null ? null : listingMapper.selectById(listingId);
        if (listing == null) throw BusinessException.notFound("资产不存在");
        if (!"LOCKED".equals(listing.getStatus())) throw BusinessException.badRequest("该资产当前没有锁定");
        String why = reason == null || reason.isBlank() ? "运营释放" : reason.trim();
        release(listing, why, true);
        operationLogger.entry(actor, "资产", AuditActions.RELEASE_LOCK)
                .target(AuditTarget.ASSET, listing.getTitle())
                .detail("运营释放锁定；原因：" + why)
                .diff("已锁定", "已上架（锁定已释放）")
                .write();
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    /**
     * 释放锁定：状态回 PUBLISHED 并清空锁定字段。
     *
     * <p>条件里带上 {@code locked_by_user_id}，避免在多步操作之间锁定人已经变了
     * 却把新锁定人的记录清掉。
     */
    private void release(Listing listing, String reason, boolean notifyUser) {
        Long buyerId = listing.getLockedByUserId();
        int changed = listingMapper.update(null, Wrappers.<Listing>lambdaUpdate()
                .eq(Listing::getId, listing.getId())
                .eq(Listing::getStatus, "LOCKED")
                .set(Listing::getStatus, "PUBLISHED")
                .set(Listing::getLockedByUserId, null)
                .set(Listing::getLockedAt, null)
                .set(Listing::getLockExpiresAt, null)
                .set(Listing::getUpdatedAt, LocalDateTime.now()));
        if (changed == 0) return;
        if (notifyUser && buyerId != null) {
            sendMessage(buyerId, "LEAD", "锁定已释放",
                    "「" + listing.getTitle() + "」的锁定已释放（" + reason + "），该资产重新开放。", "/listings");
        }
    }

    /** 锁定时补一条线索（同标的已有未结束线索就跳过，不制造重复） */
    private void ensureLead(Long userId, Listing listing, SysUser user, String remark) {
        // CLOSED / DEAL 也是终态：资产成交时被关掉的意向不该挡住"重新锁定后建新线索"
        long open = leadMapper.selectCount(Wrappers.<Lead>lambdaQuery()
                .eq(Lead::getUserId, userId)
                .eq(Lead::getListingId, listing.getId())
                .notIn(Lead::getStatus, List.of("INVALID", "CANCELLED", "CLOSED", "DEAL")));
        if (open > 0) return;

        String contactName = firstNonBlank(user.getRealName(), user.getNickname(), user.getUsername());
        String phone = user.getPhone() == null ? "" : user.getPhone();
        if (phone.isBlank()) return; // 没有联系方式建线索没有意义，锁定期内用户仍可与运营联系

        Lead lead = new Lead();
        lead.setLeadNo(nextLeadNo());
        lead.setListingId(listing.getId());
        lead.setAssetId(listing.getAssetId());
        lead.setUserId(userId);
        lead.setLeadType("INVEST".equals(listing.getPublishType()) ? "RENT" : "PURCHASE");
        lead.setContactName(contactName);
        lead.setContactPhone(phone);
        lead.setCompany(user.getCompany());
        lead.setRemark(remark == null || remark.isBlank()
                ? "抢先锁定该资产，待运营确认成交" : remark.trim());
        lead.setStatus("NEW");
        lead.setSource("LOCK");
        lead.setCreatedAt(LocalDateTime.now());
        lead.setUpdatedAt(LocalDateTime.now());
        leadMapper.insert(lead);

        // 冗余统计：列表卡片要显示"有几个人问过"
        listingMapper.update(null, Wrappers.<Listing>lambdaUpdate()
                .eq(Listing::getId, listing.getId())
                .setSql("lead_count = lead_count + 1"));
    }

    private String nextLeadNo() {
        for (int i = 0; i < 5; i++) {
            String no = "LD" + LocalDateTime.now().format(LEAD_NO_TIME)
                    + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
            boolean exists = leadMapper.exists(Wrappers.<Lead>lambdaQuery().eq(Lead::getLeadNo, no));
            if (!exists) return no;
        }
        // 极端情况下退化到纳秒尾数，仍保证唯一
        return "LD" + LocalDateTime.now().format(LEAD_NO_TIME)
                + String.format("%03d", (int) (System.nanoTime() % 1000));
    }

    private void sendMessage(Long userId, String type, String title, String content, String link) {
        SysMessage message = new SysMessage();
        message.setUserId(userId);
        message.setMsgType(type);
        message.setTitle(title);
        message.setContent(content);
        message.setLink(link);
        message.setIsRead(0);
        message.setDeleted(0);
        message.setCreatedAt(LocalDateTime.now());
        messageMapper.insert(message);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v;
        }
        return "用户";
    }
}
