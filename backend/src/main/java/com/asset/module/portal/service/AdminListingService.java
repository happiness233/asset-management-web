package com.asset.module.portal.service;

import com.asset.common.api.PageData;
import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.admin.service.AuditActions;
import com.asset.module.admin.service.AuditTarget;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.auction.service.AuctionService;
import com.asset.module.lead.entity.Lead;
import com.asset.module.lead.mapper.LeadMapper;
import com.asset.module.message.entity.SysMessage;
import com.asset.module.message.mapper.SysMessageMapper;
import com.asset.module.notice.service.AdminNoticeService;
import com.asset.module.portal.dto.AdminListingVO;
import com.asset.module.portal.dto.AssetVO;
import com.asset.module.portal.dto.ListingSaveRequest;
import com.asset.module.portal.entity.Asset;
import com.asset.module.portal.entity.Listing;
import com.asset.module.portal.mapper.AssetMapper;
import com.asset.module.portal.mapper.ListingMapper;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import com.asset.security.DataScopeService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 后台资产与发布（发布、编辑、上下架、审核、回收站）。
 *
 * <p>三条来自业务规则的硬约束，都写在这里而不是靠页面：
 * <ol>
 *   <li><b>企业/委托资产未审核通过不得上架</b>：{@code changeStatus → PUBLISHED} 时校验
 *       {@code reviewStatus = APPROVED}，否则平台就成了"帮企业绕过自己审核"的工具；</li>
 *   <li><b>下架必须填原因</b>：{@code OFFLINE} 不带原因直接拒绝，并记录时间与原因，
 *       前端要给发布主体看"为什么下架"；</li>
 *   <li><b>法拍不进锁定/成交</b>：法拍发布不允许走 PUBLISHED 以外的状态切换语义，
 *       也不提供标记成交（成交由法院裁定录入）。</li>
 * </ol>
 */
@Service
public class AdminListingService {

    private static final Logger log = LoggerFactory.getLogger(AdminListingService.class);

    private static final Set<String> STATUSES = Set.of("DRAFT", "PUBLISHED", "OFFLINE", "CLOSED");
    /**
     * 发布主体本人可以改内容的状态。
     *
     * <p>待审核（PENDING_REVIEW）不给改：提交后还能改内容，审核员看的东西和最终上架的不是同一份，
     * 审核就形同虚设。要改先撤回。
     */
    private static final Set<String> EDITABLE_BY_OWNER = Set.of("DRAFT", "REJECTED", "OFFLINE");
    /** 平台自发发布的账号 ID 约定：null 或 1 */
    private static final Long PLATFORM_ACCOUNT_ID = 1L;

    /** 成交时要关掉的「进行中」线索（口径与 LeadService.deal 一致） */
    private static final List<String> OPEN_LEAD_STATUS = List.of("NEW", "FOLLOWING", "VALID");

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 回收站保留天数：与定时任务同一配置项；配成 0/负数时按 30 天处理 */
    @Value("${app.jobs.trash-retention-days:30}")
    private int trashRetentionDays;

    private final ListingMapper listingMapper;
    private final AssetMapper assetMapper;
    private final SysUserMapper userMapper;
    private final SysMessageMapper messageMapper;
    private final ObjectMapper objectMapper;
    private final AuctionService auctionService;
    private final AdminNoticeService noticeService;
    private final DataScopeService dataScope;
    private final LeadMapper leadMapper;
    private final AdminOperationLogger operationLogger;

    public AdminListingService(ListingMapper listingMapper,
                               AssetMapper assetMapper,
                               SysUserMapper userMapper,
                               SysMessageMapper messageMapper,
                               ObjectMapper objectMapper,
                               AuctionService auctionService,
                               AdminNoticeService noticeService,
                               DataScopeService dataScope,
                               LeadMapper leadMapper,
                               AdminOperationLogger operationLogger) {
        this.listingMapper = listingMapper;
        this.assetMapper = assetMapper;
        this.userMapper = userMapper;
        this.messageMapper = messageMapper;
        this.objectMapper = objectMapper;
        this.auctionService = auctionService;
        this.noticeService = noticeService;
        this.dataScope = dataScope;
        this.leadMapper = leadMapper;
        this.operationLogger = operationLogger;
    }

    // ------------------------------------------------------------------
    //  列表 / 审核列表 / 回收站
    // ------------------------------------------------------------------

    /**
     * 后台发布列表。
     *
     * @param includeDeleted 是否只看回收站（true 时返回已逻辑删除的条目）
     * @param reviewStatus   审核状态筛选，为空不筛
     */
    public PageData<AdminListingVO> list(String publishType, String category, String status,
                                         String reviewStatus, String keyword,
                                         String cityCode, String districtCode,
                                         boolean includeDeleted, boolean excludeForeclosure,
                                         Integer page, Integer size) {
        int pageNo = page == null || page < 1 ? 1 : page;
        int pageSize = size == null || size < 1 ? 10 : Math.min(size, 100);

        // 数据范围：配置了区域的运营只能看到自己范围内的资产（SYSTEM/SUPER 或未配置 → 不限）
        DataScopeService.RegionScope scope = dataScope.current();

        // 回收站必须绕开 @TableLogic（它会把 deleted=1 全过滤掉）
        if (includeDeleted) {
            List<Listing> rows = filterByScope(listingMapper.selectDeleted(), scope);
            if (excludeForeclosure) {
                rows = rows.stream().filter(l -> !"FORECLOSURE".equals(l.getPublishType())).toList();
            }
            return PageData.of(toVOList(rows), rows.size(), 1, Math.max(rows.size(), 1));
        }

        LambdaQueryWrapper<Listing> wrapper = Wrappers.lambdaQuery();
        if (scope.restricted()) {
            // 用 EXISTS 而不是先查 assetIds：资产量大时 IN 列表会失控
            wrapper.apply(scope.existsFor("asset_id"));
        }
        if (notBlank(publishType)) wrapper.eq(Listing::getPublishType, publishType);
        // 资产与发布只管出售/招商；法拍由「法拍管理」页按场次展示，不在这里出卡片
        if (excludeForeclosure) wrapper.ne(Listing::getPublishType, "FORECLOSURE");
        if (notBlank(status)) wrapper.eq(Listing::getStatus, status);
        if (notBlank(reviewStatus)) wrapper.eq(Listing::getReviewStatus, reviewStatus);

        // 资产属性过滤：先查 asset 拿 ID 再收敛
        boolean assetFiltered = false;
        LambdaQueryWrapper<Asset> assetWrapper = Wrappers.<Asset>lambdaQuery().select(Asset::getId);
        if (notBlank(category)) {
            assetWrapper.eq(Asset::getCategory, category);
            assetFiltered = true;
        }
        if (notBlank(districtCode)) {
            assetWrapper.eq(Asset::getDistrictCode, districtCode);
            assetFiltered = true;
        } else if (notBlank(cityCode)) {
            assetWrapper.eq(Asset::getCityCode, cityCode);
            assetFiltered = true;
        }
        if (assetFiltered) {
            List<Long> assetIds = assetMapper.selectList(assetWrapper).stream().map(Asset::getId).toList();
            if (assetIds.isEmpty()) return PageData.empty(pageNo, pageSize);
            wrapper.in(Listing::getAssetId, assetIds);
        }

        if (notBlank(keyword)) {
            String kw = keyword.trim();
            List<Long> byAsset = assetMapper.selectList(Wrappers.<Asset>lambdaQuery()
                            .select(Asset::getId)
                            .and(x -> x.like(Asset::getName, kw)
                                    .or().like(Asset::getAddress, kw)
                                    .or().like(Asset::getAssetCode, kw)))
                    .stream().map(Asset::getId).toList();
            wrapper.and(x -> {
                x.like(Listing::getTitle, kw);
                if (!byAsset.isEmpty()) x.or().in(Listing::getAssetId, byAsset);
            });
        }

        Long total = listingMapper.selectCount(wrapper);
        if (total == null || total == 0) return PageData.empty(pageNo, pageSize);

        wrapper.orderByDesc(Listing::getIsTop)
                .orderByDesc(Listing::getPublishedAt)
                .orderByDesc(Listing::getId)
                .last("LIMIT " + pageSize + " OFFSET " + (long) (pageNo - 1) * pageSize);
        return PageData.of(toVOList(listingMapper.selectList(wrapper)), total, pageNo, pageSize);
    }

    /** 审核列表：只返回提交过审核的（reviewStatus 非 NONE） */
    public List<AdminListingVO> reviewList(String reviewStatus) {
        LambdaQueryWrapper<Listing> wrapper = Wrappers.<Listing>lambdaQuery()
                .isNotNull(Listing::getReviewStatus)
                .ne(Listing::getReviewStatus, "NONE");
        DataScopeService.RegionScope scope = dataScope.current();
        if (scope.restricted()) {
            wrapper.apply(scope.existsFor("asset_id"));
        }
        if (notBlank(reviewStatus)) {
            wrapper.eq(Listing::getReviewStatus, reviewStatus);
        }
        wrapper.orderByDesc(Listing::getSubmittedReviewAt).orderByDesc(Listing::getId);
        List<AdminListingVO> rows = toVOList(listingMapper.selectList(wrapper));
        // 审核队列是"列表即带材料"的设计，只能在拉取时按批次留一条痕迹：
        // 记条数而不是逐条记，否则一次打开就是几十条日志，等于把审计淹掉。
        long withDocs = rows.stream()
                .filter(vo -> vo.asset() != null && vo.asset().ownershipDocs() != null
                        && !vo.asset().ownershipDocs().isEmpty())
                .count();
        AdminPrincipal actor = AuthContext.get();
        // 只读账号的 VO 里权属材料已被 AssetVO.fromAdmin 置空，没真正下发，不记「已查看」
        if (withDocs > 0 && (actor == null || !actor.readOnly())) {
            operationLogger.logMaterialView(actor, "资产", "审核队列",
                    "权属证明（" + withDocs + " 条）");
        }
        return rows;
    }

    /**
     * 回收站的行按数据范围过滤。
     *
     * <p>回收站走的是裸 SQL（{@code @TableLogic} 会把 deleted=1 全过滤掉），
     * 没法在 SQL 里直接加 EXISTS 条件，所以这里先在内存按区域筛一遍。
     */
    private List<Listing> filterByScope(List<Listing> rows, DataScopeService.RegionScope scope) {
        if (!scope.restricted() || rows.isEmpty()) return rows;
        List<Long> assetIds = rows.stream().map(Listing::getAssetId).filter(Objects::nonNull).distinct().toList();
        if (assetIds.isEmpty()) return List.of();
        Map<Long, String> regions = new HashMap<>();
        for (Asset a : assetMapper.selectBatchIds(assetIds)) {
            regions.put(a.getId(), a.getRegion());
        }
        return rows.stream()
                .filter(r -> scope.contains(regions.get(r.getAssetId())))
                .toList();
    }

    // ------------------------------------------------------------------
    //  成交（资产侧入口）
    // ------------------------------------------------------------------

    /**
     * 从「资产与发布」直接标记成交，或确认用户抢先锁定的成交。
     *
     * <p>两个入口（直接标记成交 / 确认锁定成交）合成一套事务，保证状态与线索同步更新：
     * <ol>
     *   <li>发布 → {@code DEALT} + 成交时间 / 来源 / 备注；锁定成交还要清掉锁定字段；</li>
     *   <li>锁定成交时把<b>锁定人</b>的线索置 {@code DEAL}（否则线索列表里
     *       买受人还挂着「新线索」）；其余进行中线索全部 {@code CLOSED}；</li>
     *   <li>给发布方、锁定人、其他意向人分别发站内信；</li>
     *   <li>写 {@code DEAL_ASSET} 审计。</li>
     * </ol>
     *
     * <p>与 {@code LeadService.deal} 一样用**条件更新** {@code WHERE status = 预期状态}：
     * 并发下两个运营同时点成交，只有一个人能成功，另一个拿到明确提示而不是把状态覆盖两次。
     *
     * @param fromLock true = 确认锁定成交（要求当前为 LOCKED），false = 普通标记成交
     */
    @Transactional
    public void dealByListing(Long id, String remark, boolean fromLock, AdminPrincipal actor) {
        // 成交涉及金额与权责，运营管理员必须写备注；SYSTEM / SUPER 可省略
        boolean senior = actor != null && (actor.isSystem() || actor.isSuper());
        if (!senior && (remark == null || remark.isBlank())) {
            throw BusinessException.badRequest(
                    (fromLock ? "确认成交" : "标记成交") + "需填写备注（成交方式、买受人、依据等）");
        }

        Listing listing = id == null ? null : listingMapper.selectById(id);
        if (listing == null) throw BusinessException.notFound("资产不存在");
        if ("FORECLOSURE".equals(listing.getPublishType())) {
            throw BusinessException.badRequest("法拍标的由法院裁定成交，平台不提供锁定/标记成交");
        }
        if ("DEALT".equals(listing.getStatus())) {
            throw BusinessException.badRequest("该资产已是成交状态");
        }
        String expected = fromLock ? "LOCKED" : "PUBLISHED";
        if (fromLock && !"LOCKED".equals(listing.getStatus())) {
            throw BusinessException.badRequest("该资产不处于锁定状态");
        }
        if (!fromLock && !"PUBLISHED".equals(listing.getStatus())) {
            throw BusinessException.badRequest("只有在售资产可以标记成交");
        }

        Long buyerId = fromLock ? listing.getLockedByUserId() : null;
        LocalDateTime now = LocalDateTime.now();
        LambdaUpdateWrapper<Listing> update = Wrappers.<Listing>lambdaUpdate()
                .eq(Listing::getId, id)
                .eq(Listing::getStatus, expected)
                .set(Listing::getStatus, "DEALT")
                .set(Listing::getDealtAt, now)
                .set(Listing::getDealSource, fromLock ? "USER_FIRST" : "ADMIN")
                .set(Listing::getDealRemark, blankToNull(remark))
                .set(Listing::getReviewStatus, "NONE")
                .set(Listing::getUpdatedAt, now);
        if (fromLock) {
            update.set(Listing::getLockedByUserId, null)
                    .set(Listing::getLockedAt, null)
                    .set(Listing::getLockExpiresAt, null);
        }
        if (listingMapper.update(null, update) == 0) {
            throw BusinessException.badRequest("资产状态已变化，请刷新后重试");
        }

        // 未结束的意向必须一起关：成交后还留着「新线索 / 跟进中」，运营会以为还能继续撮合
        List<Lead> openLeads = leadMapper.selectList(Wrappers.<Lead>lambdaQuery()
                .eq(Lead::getListingId, id)
                .in(Lead::getStatus, OPEN_LEAD_STATUS));
        Long winnerLeadId = null;
        if (fromLock && buyerId != null) {
            winnerLeadId = openLeads.stream()
                    .filter(l -> buyerId.equals(l.getUserId()))
                    .max(java.util.Comparator.comparing(Lead::getCreatedAt,
                            java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                    .map(Lead::getId).orElse(null);
            if (winnerLeadId != null) {
                leadMapper.update(null, Wrappers.<Lead>lambdaUpdate()
                        .eq(Lead::getId, winnerLeadId)
                        .set(Lead::getStatus, "DEAL")
                        .set(Lead::getHandledAt, now));
            }
        }
        LambdaUpdateWrapper<Lead> close = Wrappers.<Lead>lambdaUpdate()
                .eq(Lead::getListingId, id)
                .in(Lead::getStatus, OPEN_LEAD_STATUS)
                .set(Lead::getStatus, "CLOSED");
        if (winnerLeadId != null) close.ne(Lead::getId, winnerLeadId);
        leadMapper.update(null, close);

        // 通知：发布方 / 锁定人 / 其他意向人，同一人不重复发
        notifyOwner(listing, "资产已标记成交",
                "你的「" + listing.getTitle() + "」已成交，资产已锁定并停止接受新的意向。");
        java.util.Set<Long> notified = new java.util.HashSet<>();
        if (fromLock && buyerId != null) {
            notifyUser(buyerId, "LEAD", "恭喜，成交已确认",
                    "「" + listing.getTitle() + "」的成交已由平台确认，后续由运营联系你办理手续。",
                    "/my/leads");
            notified.add(buyerId);
        }
        for (Lead lead : openLeads) {
            if (lead.getUserId() == null || notified.contains(lead.getUserId())) continue;
            notified.add(lead.getUserId());
            notifyUser(lead.getUserId(), "LEAD", "资产已成交",
                    "你提交过意向的「" + listing.getTitle() + "」已成交，本次无法继续对接，可查看其他同类资产。",
                    "/listings");
        }

        operationLogger.log(actor, "资产", "DEAL_ASSET", "资产", listing.getTitle(),
                fromLock ? "用户抢先锁定后确认成交" : "标记成交",
                (remark == null || remark.isBlank()) ? "" : "备注：" + remark.trim(),
                fromLock ? "已锁定（待成交）" : "在售", "已成交 / 资产 DEALT");
        log.info("资产 {} 成交（来源 {}），关闭同标的进行中线索 {} 条",
                id, fromLock ? "USER_FIRST" : "ADMIN", openLeads.size());
    }

    private void notifyUser(Long userId, String type, String title, String content, String link) {
        SysMessage message = new SysMessage();
        message.setUserId(userId);
        message.setMsgType(type);
        message.setTitle(title);
        message.setContent(content);
        message.setLink(link);
        message.setIsRead(0);
        messageMapper.insert(message);
    }

    /**
     * 清理超过保留期的回收站条目（物理删除）。
     *
     * <p>回收站超期清理由服务端定时任务执行。
     * 这里由定时任务调用，也保留给手动触发接口。
     *
     * <p><b>只删 listing 行</b>：asset 可能被别的发布复用，线索与浏览记录有业务与审计价值，
     * 都不跟着删。删除条件强制 {@code deleted = 1}，误传 id 也删不掉在售资产。
     */
    @Transactional
    public int purgeExpiredTrash(int days, AdminPrincipal actor) {
        int retention = days <= 0 ? 30 : days;
        List<Listing> rows = listingMapper.selectExpiredDeleted(retention);
        int purged = 0;
        for (Listing row : rows) {
            purged += listingMapper.purgeById(row.getId());
        }
        if (purged > 0) {
            operationLogger.log(actor, "资产", "PURGE_ASSET", "资产", purged + " 条",
                    "清理超期回收站", "保留期 " + retention + " 天，物理删除 " + purged + " 条",
                    "回收站超期 " + purged + " 条", "已彻底删除");
            log.info("回收站清理：物理删除 {} 条（保留期 {} 天）", purged, retention);
        }
        return purged;
    }

    // ------------------------------------------------------------------
    //  回收站彻底删除（H7.3）
    // ------------------------------------------------------------------

    /**
     * 彻底删除单条：物理删除，不可恢复。
     *
     * <p>四条边界，缺一条就会变成"点错一下资产没了"或"删完库里全是死链"：
     * <ol>
     *   <li><b>只能在回收站里删</b>：条件强制 {@code deleted = 1}，在售资产传错 id 也删不掉；</li>
     *   <li><b>成交凭证不放行</b>：存在 {@code DEAL} 线索时拒绝——成交记录要可追溯，
     *       物理删掉标的会让这条成交变成"没有标的的成交"；</li>
     *   <li><b>从属数据一起清</b>：收藏 / 浏览历史 / 开拍提醒是"用户挂在这个标的上"的引用，
     *       标的不存在后不清理就会变成点进去 404 的死链；</li>
     *   <li><b>未结束的线索置 CLOSED</b>：线索本身保留（业务凭证），但标的都没了，
     *       不能还挂着「跟进中」让运营去跟进一个不存在的资产。</li>
     * </ol>
     *
     * <p>权限：与前端「彻底删除」一致，仅 SYSTEM / SUPER。运营管理员只能删到回收站。
     */
    @Transactional
    public void purge(Long id, AdminPrincipal actor) {
        purgeOne(id, actor);
    }

    /**
     * 批量彻底删除（清空回收站）。
     *
     * <p>逐条处理、逐条给出原因：一条失败（比如有成交线索）不能把整批回滚，
     * 用户需要知道"哪几条没删掉、为什么"。
     *
     * @return {@code {purged, skipped: [{id, reason}]}}
     */
    @Transactional
    public Map<String, Object> batchPurge(List<Long> ids, AdminPrincipal actor) {
        assertPurgeAllowed(actor);
        if (ids == null || ids.isEmpty()) {
            throw BusinessException.badRequest("请选择要删除的资产");
        }
        if (ids.size() > 200) {
            throw BusinessException.badRequest("单次最多彻底删除 200 条");
        }
        int purged = 0;
        List<Map<String, Object>> skipped = new ArrayList<>();
        for (Long id : ids) {
            try {
                purgeOne(id, actor);
                purged++;
            } catch (BusinessException e) {
                Map<String, Object> row = new HashMap<>();
                row.put("id", id);
                row.put("reason", e.getMessage());
                skipped.add(row);
            }
        }
        Map<String, Object> result = new HashMap<>();
        result.put("purged", purged);
        result.put("skipped", skipped);
        return result;
    }

    /** 手动清理超期回收站（与定时任务 `trashExpired` 共用同一方法，重复执行幂等） */
    @Transactional
    public int purgeExpiredNow(AdminPrincipal actor) {
        int retention = trashRetentionDays <= 0 ? 30 : trashRetentionDays;
        return purgeExpiredTrash(retention, actor);
    }

    private void purgeOne(Long id, AdminPrincipal actor) {
        assertPurgeAllowed(actor);
        Listing listing = listingMapper.selectByIdIncludingDeleted(id);
        if (listing == null) throw BusinessException.notFound("资产不存在");
        if (listing.getDeleted() == null || listing.getDeleted() != 1) {
            throw BusinessException.badRequest("请先删除到回收站后再彻底删除");
        }
        Long dealLeads = leadMapper.selectCount(Wrappers.<Lead>lambdaQuery()
                .eq(Lead::getListingId, id)
                .eq(Lead::getStatus, "DEAL"));
        if (dealLeads != null && dealLeads > 0) {
            throw BusinessException.badRequest("该资产已有成交线索，成交凭证需可追溯，不能彻底删除");
        }
        int closedLeads = leadMapper.update(null, Wrappers.<Lead>lambdaUpdate()
                .eq(Lead::getListingId, id)
                .in(Lead::getStatus, OPEN_LEAD_STATUS)
                .set(Lead::getStatus, "CLOSED"));
        int favorites = listingMapper.purgeFavorites(id);
        int history = listingMapper.purgeViewHistory(id);
        int reminders = listingMapper.purgeAuctionReminders(id);
        if (listingMapper.purgeById(id) == 0) {
            throw BusinessException.badRequest("该资产已不在回收站，无需彻底删除");
        }
        operationLogger.log(actor, "资产", "PURGE_ASSET", "资产", listing.getTitle(),
                "彻底删除（不可恢复）",
                "关闭未结束线索 " + closedLeads + " 条；清理收藏 " + favorites
                        + " / 浏览历史 " + history + " / 开拍提醒 " + reminders,
                    "回收站（CLOSED）", "已彻底删除（不可恢复）");
        log.info("彻底删除资产 id={} 标题={}，清理收藏{} 浏览{} 提醒{}",
                id, listing.getTitle(), favorites, history, reminders);
    }

    /** 彻底删除是"不可恢复"操作，只给系统管理员与超管 */
    private void assertPurgeAllowed(AdminPrincipal actor) {
        if (actor == null || (!actor.isSystem() && !actor.isSuper())) {
            throw BusinessException.forbidden("仅系统管理员或超级管理员可彻底删除资产");
        }
    }

    // ------------------------------------------------------------------
    //  督促提交审核（后台不代提交）
    // ------------------------------------------------------------------

    /**
     * 督促发布主体自行提交审核。
     *
     * <p><b>只提醒、不代交</b>：提交审核是发布主体对信息真实性负责的意思表示，
     * 平台代交等于既当发起人又当审核方，责任不清。所以这里只做三件事：
     * 发站内信、记 24 小时防重时间、写审计；<b>状态与审核结论一律不动</b>。
     *
     * <p>拒绝的四种情况：已在审核中（催了也没用）、平台自营（没有"主体"可催）、
     * 已通过并上架（没有待办）、24 小时内催过（防刷屏）。
     */
    @Transactional
    public void remindReview(Long id, AdminPrincipal actor) {
        Listing listing = require(id);
        if ("PENDING".equals(listing.getReviewStatus())) {
            throw BusinessException.badRequest("该资产已在审核中，无需督促");
        }
        Long ownerId = listing.getOwnerAccountId();
        if (ownerId == null || PLATFORM_ACCOUNT_ID.equals(ownerId)) {
            throw BusinessException.badRequest("平台自营资产无需督促");
        }
        if ("APPROVED".equals(listing.getReviewStatus()) && "PUBLISHED".equals(listing.getStatus())) {
            throw BusinessException.badRequest("该资产已通过审核并上架，无需督促提交审核");
        }
        LocalDateTime last = listing.getLastReviewReminderAt();
        if (last != null && last.isAfter(LocalDateTime.now().minusHours(24))) {
            throw BusinessException.badRequest("24 小时内已督促过，请勿重复发送");
        }
        String reason = "REJECTED".equals(listing.getReviewStatus())
                ? "审核未通过（" + (notBlank(listing.getReviewRemark())
                    ? listing.getReviewRemark() : "信息不完整") + "）"
                : "仍处于草稿、尚未提交审核";
        notifyUser(ownerId, "SYSTEM", "请提交资产审核",
                "你发布的「" + listing.getTitle() + "」" + reason
                        + "。请在「我发布的资产」中修改后自行提交平台审核，审核通过后才会上架。",
                "/my/listings");
        LocalDateTime now = LocalDateTime.now();
        listingMapper.update(null, Wrappers.<Listing>lambdaUpdate()
                .eq(Listing::getId, id)
                .set(Listing::getLastReviewReminderAt, now));
        operationLogger.log(actor, "资产", "REMIND_REVIEW", "资产", listing.getTitle(),
                "督促提交审核", reason,
                "待提交审核", "已督促（24h 内不重复）");
    }

    // ------------------------------------------------------------------
    //  保存（新增 / 编辑）
    // ------------------------------------------------------------------

    @Transactional
    public AdminListingVO save(ListingSaveRequest req) {
        return doSave(req, req.ownerAccountId(), false);
    }

    /**
     * 企业自助发布 / 编辑（D8）。
     *
     * <p>与后台保存共用同一套写入逻辑，但三处被强制改写：
     * <ul>
     *   <li>发布主体固定为登录人，**不接受请求体指定**——否则企业可以把资产挂到别人名下；</li>
     *   <li>新建一律 {@code DRAFT + reviewStatus=NONE}，提交审核是独立动作；</li>
     *   <li>编辑后审核结论归零：内容变了还留着上次的 APPROVED，等于用旧审核结论背书新内容。</li>
     * </ul>
     */
    @Transactional
    public AdminListingVO saveOwned(ListingSaveRequest req, Long ownerId) {
        if (req.id() != null) {
            Listing exists = require(req.id());
            if (!Objects.equals(exists.getOwnerAccountId(), ownerId)) {
                throw BusinessException.forbidden("只能编辑自己发布的资产");
            }
            if (!EDITABLE_BY_OWNER.contains(exists.getStatus())) {
                throw BusinessException.badRequest("当前状态不可编辑，请先撤回审核或等待审核结果");
            }
        }
        return doSave(req, ownerId, true);
    }

    private AdminListingVO doSave(ListingSaveRequest req, Long ownerId, boolean selfService) {
        if (req.asset() == null || !notBlank(req.asset().name())) {
            throw BusinessException.badRequest("请填写资产名称");
        }
        if (!notBlank(req.title())) {
            throw BusinessException.badRequest("请填写发布标题");
        }
        if (!notBlank(req.publishType())) {
            throw BusinessException.badRequest("请选择发布形式");
        }
        if (selfService && "FORECLOSURE".equals(req.publishType())) {
            // 司法拍卖只能由法院及其委托的辅助机构发布，企业不具备该法律主体资格
            throw BusinessException.forbidden("司法拍卖只能由平台发布，企业可发布出售或招商");
        }

        boolean platformOwned = ownerId == null || PLATFORM_ACCOUNT_ID.equals(ownerId);
        String status = selfService
                ? "DRAFT"
                : (notBlank(req.status()) ? req.status() : "DRAFT");
        assertStatus(status);

        Asset asset;
        Listing listing;
        if (req.id() == null) {
            asset = new Asset();
            applyAsset(asset, req.asset(), true);
            asset.setOwnerAccountId(ownerId);
            asset.setCreatedBy(currentAccountId());
            assetMapper.insert(asset);

            listing = new Listing();
            listing.setAssetId(asset.getId());
            applyListing(listing, req);
            listing.setStatus(status);
            // 平台自行发布无需审核；企业/委托发布要等主体**自己点提交**才进待审队列，
            // 后台代建草稿不算"已提交"（否则审核列表会冒出没人提交过的草稿）
            listing.setReviewStatus(platformOwned || selfService ? "NONE" : "PENDING");
            listing.setOwnerAccountId(ownerId);
            listing.setPublishSource("SELF");
            listing.setCreatedBy(currentAccountId());
            if ("PUBLISHED".equals(status)) {
                assertCanPublish(listing);
                listing.setPublishedAt(LocalDateTime.now());
            }
            listingMapper.insert(listing);
            if ("FORECLOSURE".equals(listing.getPublishType())) {
                auctionService.createSessionForListing(listing);
            }
        } else {
            listing = listingMapper.selectById(req.id());
            if (listing == null) throw BusinessException.notFound("资产不存在或已删除");
            asset = assetMapper.selectById(listing.getAssetId());
            if (asset == null) throw BusinessException.notFound("关联资产不存在");

            applyAsset(asset, req.asset(), false);
            assetMapper.updateById(asset);

            applyListing(listing, req);
            listing.setStatus(status);
            if (selfService) {
                // 改了内容就要重审：留着上一个 APPROVED 等于让旧结论给新内容背书
                listing.setReviewStatus("NONE");
                listing.setReviewRemark(null);
                listing.setReviewedAt(null);
                listing.setReviewerId(null);
                listing.setSubmittedReviewAt(null);
            }
            if ("PUBLISHED".equals(status)) {
                assertCanPublish(listing);
                if (listing.getPublishedAt() == null) listing.setPublishedAt(LocalDateTime.now());
            }
            listingMapper.updateById(listing);
            if ("FORECLOSURE".equals(listing.getPublishType())) {
                auctionService.createSessionForListing(listing);
            }
        }
        log.info("保存发布 {}（{}，状态 {}，自助={}）",
                listing.getId(), listing.getTitle(), listing.getStatus(), selfService);
        // 企业/委托自助保存由各自的流程留痕，这里只记后台管理员的写操作
        if (!selfService) {
            operationLogger.entry(AuthContext.get(), "资产", AuditActions.SAVE_ASSET)
                    .target(AuditTarget.ASSET, listing.getTitle())
                    .detail((req.id() == null ? "新建发布" : "编辑发布")
                            + "（ID " + listing.getId() + "）")
                    .diff(req.id() == null ? "暂无" : "编辑前", "状态：" + assetStatusLabel(listing.getStatus()))
                    .write();
        }
        return toVOList(List.of(listing)).get(0);
    }

    // ------------------------------------------------------------------
    //  上下架 / 关闭
    // ------------------------------------------------------------------

    @Transactional
    public void changeStatus(Long id, String status, String reason) {
        assertStatus(status);
        Listing listing = require(id);

        if ("PUBLISHED".equals(status)) {
            assertCanPublish(listing);
        }
        LambdaUpdateWrapper<Listing> update = Wrappers.<Listing>lambdaUpdate().eq(Listing::getId, id);
        update.set(Listing::getStatus, status);

        if ("PUBLISHED".equals(status)) {
            update.set(Listing::getPublishedAt,
                    listing.getPublishedAt() == null ? LocalDateTime.now() : listing.getPublishedAt());
            // 重新上架清空下架原因：原因只描述"这一次为什么下线"，不该跟着资产一辈子
            update.set(Listing::getOfflineReason, null).set(Listing::getOfflineAt, null);
        } else if ("OFFLINE".equals(status)) {
            if (!notBlank(reason)) {
                throw BusinessException.badRequest("下架必须填写原因，发布主体需要知道为什么被下架");
            }
            update.set(Listing::getOfflineReason, reason.trim()).set(Listing::getOfflineAt, LocalDateTime.now());
            notifyOwner(listing, "资产已下架", "「" + listing.getTitle() + "」已被平台下架，原因："
                    + reason.trim() + "。修改后可重新提交上架。");
        } else if ("CLOSED".equals(status)) {
            update.set(Listing::getClosedAt, LocalDateTime.now());
        }
        listingMapper.update(null, update);
        String action = switch (status) {
            case "PUBLISHED" -> AuditActions.PUBLISH_ASSET;
            case "OFFLINE" -> AuditActions.OFFLINE_ASSET;
            case "CLOSED" -> AuditActions.CLOSE_ASSET;
            default -> AuditActions.SAVE_ASSET;
        };
        operationLogger.entry(AuthContext.get(), "资产", action)
                .target(AuditTarget.ASSET, listing.getTitle())
                .detail("变更发布状态"
                        + ("OFFLINE".equals(status) && notBlank(reason) ? "；原因：" + reason.trim() : ""))
                .diff(assetStatusLabel(listing.getStatus()), assetStatusLabel(status))
                .write();
    }

    // ------------------------------------------------------------------
    //  审核
    // ------------------------------------------------------------------

    @Transactional
    public void review(Long id, boolean approved, String remark) {
        Listing listing = require(id);
        if (!"PENDING".equals(listing.getReviewStatus())) {
            throw BusinessException.badRequest("该资产当前不在待审核状态");
        }
        if (!approved && !notBlank(remark)) {
            throw BusinessException.badRequest("驳回必须填写原因，发布方需要知道该怎么改");
        }

        LambdaUpdateWrapper<Listing> update = Wrappers.<Listing>lambdaUpdate()
                .eq(Listing::getId, id)
                .set(Listing::getReviewStatus, approved ? "APPROVED" : "REJECTED")
                .set(Listing::getReviewRemark, approved ? null : remark.trim())
                .set(Listing::getReviewedAt, LocalDateTime.now())
                .set(Listing::getReviewerId, currentAccountId());
        if (approved) {
            // 通过即上架：审核的目的就是让它能对外展示，再要人工点一次上架纯属多余
            update.set(Listing::getStatus, "PUBLISHED")
                    .set(Listing::getPublishedAt,
                            listing.getPublishedAt() == null ? LocalDateTime.now() : listing.getPublishedAt());
        } else {
            // 驳回退回「已驳回」（等同草稿，前台不可见）：留在待审队列里会让人误以为还要再审一次
            update.set(Listing::getStatus, "REJECTED");
        }
        listingMapper.update(null, update);

        notifyOwner(listing, approved ? "资产审核通过" : "资产审核未通过",
                approved
                        ? "「" + listing.getTitle() + "」已通过审核并上架。"
                        : "「" + listing.getTitle() + "」未通过审核，原因：" + remark.trim() + "。请修改后重新提交。");
        operationLogger.entry(AuthContext.get(), "审核中心", AuditActions.REVIEW_ASSET)
                .target(AuditTarget.ASSET, listing.getTitle())
                .detail(approved ? "审核通过并自动上架"
                        : "审核驳回，原因：" + remark.trim())
                .diff("待审核", approved ? "已通过 / 已上架" : "已驳回")
                .write();
    }

    // ------------------------------------------------------------------
    //  发布主体自助（企业 / 个人委托在自己的页面操作）
    // ------------------------------------------------------------------

    /** 后台单条详情（法拍场次详情页要用它取关联发布） */
    public AdminListingVO byId(Long id) {
        Listing row = require(id);
        AdminListingVO vo = toVOList(List.of(row)).get(0);
        AdminPrincipal actor = AuthContext.get();
        if (vo.asset() != null && vo.asset().ownershipDocs() != null
                && !vo.asset().ownershipDocs().isEmpty()
                && (actor == null || !actor.readOnly())) {
            operationLogger.logMaterialView(actor, "资产",
                    vo.title() == null ? String.valueOf(id) : vo.title(), "权属证明");
        }
        return vo;
    }

    /** 按 ID 批量取发布（收藏 / 浏览记录等关联展示用），缺失的跳过 */
    public List<AdminListingVO> listByIds(java.util.Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        List<Listing> rows = listingMapper.selectBatchIds(ids);
        return toVOList(rows);
    }

    /** 我发布的资产（回收站里的不算） */
    public List<AdminListingVO> listMine(Long ownerId) {
        List<Listing> rows = listingMapper.selectList(Wrappers.<Listing>lambdaQuery()
                .eq(Listing::getOwnerAccountId, ownerId)
                .orderByDesc(Listing::getId));
        return toVOList(rows);
    }

    /** 提交审核：DRAFT / REJECTED / OFFLINE → PENDING_REVIEW + reviewStatus=PENDING */
    @Transactional
    public void submitReview(Long id, Long ownerId) {
        Listing listing = requireOwned(id, ownerId);
        if (!Set.of("DRAFT", "REJECTED", "OFFLINE").contains(listing.getStatus())) {
            throw BusinessException.badRequest("当前状态不能提交审核，请先等待审核结果或撤回");
        }
        listingMapper.update(null, Wrappers.<Listing>lambdaUpdate()
                .eq(Listing::getId, id)
                .set(Listing::getStatus, "PENDING_REVIEW")
                .set(Listing::getReviewStatus, "PENDING")
                .set(Listing::getReviewRemark, null)
                .set(Listing::getSubmittedReviewAt, LocalDateTime.now()));
        // 后台待办走协同消息：审核员不需要去翻用户端系统消息
        noticeService.push("ASSET_REVIEW", "有资产待审核",
                "「" + listing.getTitle() + "」已提交平台审核，请在「审核中心 → 资产审核」处理。",
                "/admin/review-center", "ALL");
    }

    /** 撤回审核：PENDING_REVIEW → DRAFT（还回可编辑状态） */
    @Transactional
    public void withdrawReview(Long id, Long ownerId) {
        Listing listing = requireOwned(id, ownerId);
        if (!"PENDING_REVIEW".equals(listing.getStatus())) {
            throw BusinessException.badRequest("只有待审核状态可以撤回");
        }
        listingMapper.update(null, Wrappers.<Listing>lambdaUpdate()
                .eq(Listing::getId, id)
                .set(Listing::getStatus, "DRAFT")
                .set(Listing::getReviewStatus, "NONE")
                .set(Listing::getSubmittedReviewAt, null));
    }

    /**
     * 发布主体自己上下架。
     *
     * <p>能上架的前提是**审核已通过**：企业不能靠"自己点一下上架"绕过平台审核。
     */
    @Transactional
    public void changeStatusOwned(Long id, String status, String reason, Long ownerId) {
        if (!Set.of("PUBLISHED", "OFFLINE", "DRAFT", "CLOSED").contains(status)) {
            throw BusinessException.badRequest("该状态不支持自助变更");
        }
        Listing listing = requireOwned(id, ownerId);
        if ("PUBLISHED".equals(status)) {
            assertCanPublish(listing);
            if (!"APPROVED".equals(listing.getReviewStatus())) {
                throw BusinessException.badRequest("资产需通过平台审核后才能上架");
            }
        }
        LambdaUpdateWrapper<Listing> update = Wrappers.<Listing>lambdaUpdate().eq(Listing::getId, id)
                .set(Listing::getStatus, status);
        if ("PUBLISHED".equals(status)) {
            update.set(Listing::getPublishedAt,
                            listing.getPublishedAt() == null ? LocalDateTime.now() : listing.getPublishedAt())
                    .set(Listing::getOfflineReason, null)
                    .set(Listing::getOfflineAt, null);
        } else if ("OFFLINE".equals(status)) {
            if (!notBlank(reason)) {
                throw BusinessException.badRequest("下架必须填写原因，方便你日后回看");
            }
            update.set(Listing::getOfflineReason, reason.trim())
                    .set(Listing::getOfflineAt, LocalDateTime.now());
        } else if ("CLOSED".equals(status)) {
            update.set(Listing::getClosedAt, LocalDateTime.now());
        }
        listingMapper.update(null, update);
    }

    private Listing requireOwned(Long id, Long ownerId) {
        Listing listing = require(id);
        if (!Objects.equals(listing.getOwnerAccountId(), ownerId)) {
            throw BusinessException.forbidden("只能操作自己发布的资产");
        }
        return listing;
    }

    // ------------------------------------------------------------------
    //  回收站
    // ------------------------------------------------------------------

    @Transactional
    public void delete(Long id, String reason) {
        deleteInternal(id, reason, true);
    }

    @Transactional
    public void batchDelete(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        // 逐条 delete() 会写出 N 条 DELETE_ASSET 把审计淹没，批量只留一条汇总
        for (Long id : ids) deleteInternal(id, "后台批量删除", false);
        operationLogger.entry(AuthContext.get(), "资产", AuditActions.BATCH_ASSET)
                .target(AuditTarget.ASSET, ids.size() + " 条资产")
                .detail("批量移入回收站")
                .diff("在售 / 草稿等原状态", "已移入回收站")
                .write();
    }

    private void deleteInternal(Long id, String reason, boolean audit) {
        Listing listingBefore = require(id);
        listingMapper.update(null, Wrappers.<Listing>lambdaUpdate()
                .eq(Listing::getId, id)
                .set(Listing::getStatus, "CLOSED")
                .set(Listing::getDeleted, 1)
                .set(Listing::getDeletedAt, LocalDateTime.now())
                .set(Listing::getDeleteReason, notBlank(reason) ? reason.trim() : "后台删除")
                .set(Listing::getDeletedBy, currentAccountId()));
        if (audit) {
            operationLogger.entry(AuthContext.get(), "资产", AuditActions.DELETE_ASSET)
                    .target(AuditTarget.ASSET, listingBefore.getTitle())
                    .detail("移入回收站（逻辑删除）"
                            + (notBlank(reason) ? "；原因：" + reason.trim() : ""))
                    .diff(assetStatusLabel(listingBefore.getStatus()), "已移入回收站")
                    .write();
        }
    }

    @Transactional
    public void restore(Long id) {
        Listing listing = listingMapper.selectByIdIncludingDeleted(id);
        if (listing == null) throw BusinessException.notFound("资产不存在");
        if (listing.getDeleted() == null || listing.getDeleted() != 1) {
            // 不在回收站却调恢复：以前会顺手把状态改成草稿，等于"点一下恢复就下架了"
            throw BusinessException.badRequest("该资产不在回收站，无需恢复");
        }
        // 恢复后回到草稿：直接恢复成"在售"等于绕过下架时的原因决策
        listingMapper.restoreById(id);
        operationLogger.entry(AuthContext.get(), "资产", AuditActions.RESTORE_ASSET)
                .target(AuditTarget.ASSET, listing.getTitle())
                .detail("从回收站恢复，状态回到草稿")
                .diff("回收站", "草稿")
                .write();
    }

    /** 状态码转人话：审计「前后值」给运营看，不写 PENDING_REVIEW 这种程序语言 */
    private String assetStatusLabel(String status) {
        if (status == null) return "未知";
        return switch (status) {
            case "DRAFT" -> "草稿";
            case "PENDING_REVIEW" -> "待审核";
            case "PUBLISHED" -> "已上架";
            case "REJECTED" -> "已驳回";
            case "OFFLINE" -> "已下架";
            case "CLOSED" -> "已关闭";
            case "LOCKED" -> "已锁定";
            case "DEALT" -> "已成交";
            default -> status;
        };
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    private void assertCanPublish(Listing listing) {
        Long owner = listing.getOwnerAccountId();
        boolean platformOwned = owner == null || PLATFORM_ACCOUNT_ID.equals(owner);
        if (!platformOwned && !"APPROVED".equals(listing.getReviewStatus())) {
            throw BusinessException.badRequest("企业 / 委托发布的资产需通过平台审核后才能上架");
        }
        if ("FORECLOSURE".equals(listing.getPublishType()) && "CLOSED".equals(listing.getStatus())) {
            throw BusinessException.badRequest("法拍发布请通过场次管理关闭，不走资产关闭");
        }
    }

    private void assertStatus(String status) {
        if (!STATUSES.contains(status)) {
            throw BusinessException.badRequest("资产状态不合法");
        }
    }

    private Listing require(Long id) {
        Listing listing = id == null ? null : listingMapper.selectById(id);
        if (listing == null) throw BusinessException.notFound("资产不存在或已删除");
        return listing;
    }

    private void applyListing(Listing listing, ListingSaveRequest req) {
        listing.setPublishType(req.publishType());
        listing.setTitle(req.title().trim());
        listing.setSummary(blankToNull(req.summary()));
        listing.setPrice(req.price());
        listing.setPriceUnit(blankToNull(req.priceUnit()));
        listing.setNegotiable(Boolean.TRUE.equals(req.negotiable()) ? 1 : 0);
        listing.setRentPrice(req.rentPrice());
        listing.setRentUnit(blankToNull(req.rentUnit()));
        listing.setLeaseTerm(blankToNull(req.leaseTerm()));
        listing.setInvestCondition(blankToNull(req.investCondition()));
        listing.setStartPrice(req.startPrice());
        listing.setDeposit(req.deposit());
        listing.setSignupStart(parse(req.signupStart()));
        listing.setSignupEnd(parse(req.signupEnd()));
        listing.setAuctionTime(parse(req.auctionTime()));
        listing.setCourtName(blankToNull(req.courtName()));
        listing.setCaseNo(blankToNull(req.caseNo()));
        listing.setEntrustNo(blankToNull(req.entrustNo()));
        listing.setAnnouncementSource(blankToNull(req.announcementSource()));
    }

    private void applyAsset(Asset asset, ListingSaveRequest.AssetInput input, boolean creating) {
        if (!notBlank(input.category())) {
            throw BusinessException.badRequest("请选择资产类型");
        }
        asset.setName(input.name().trim());
        asset.setCategory(input.category());
        asset.setRegion(blankToNull(input.region()));
        asset.setProvinceCode(blankToNull(input.provinceCode()));
        asset.setCityCode(blankToNull(input.cityCode()));
        asset.setDistrictCode(blankToNull(input.districtCode()));
        asset.setRegionPath(blankToNull(input.regionPath()));
        asset.setAddress(blankToNull(input.address()));
        asset.setArea(input.area());
        asset.setFloorInfo(blankToNull(input.floorInfo()));
        asset.setYearBuilt(input.yearBuilt());
        asset.setOrientation(blankToNull(input.orientation()));
        asset.setStructure(blankToNull(input.structure()));
        asset.setOwnerName(blankToNull(input.ownerName()));
        asset.setCoverUrl(blankToNull(input.coverUrl()));
        asset.setImages(writeJson(input.images()));
        asset.setAttachments(writeJson(input.ownershipDocs()));
        asset.setDescription(blankToNull(input.description()));
        asset.setStatus(notBlank(input.status()) ? input.status() : "ONLINE");
        if (creating) {
            asset.setAssetCode(notBlank(input.assetCode()) ? input.assetCode().trim() : nextAssetCode());
            asset.setDeleted(0);
        }
    }

    private String nextAssetCode() {
        return "A" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE)
                + String.format("%04d", (int) (Math.random() * 10000));
    }

    private void notifyOwner(Listing listing, String title, String content) {
        Long owner = listing.getOwnerAccountId();
        if (owner == null || PLATFORM_ACCOUNT_ID.equals(owner)) return;
        SysMessage message = new SysMessage();
        message.setUserId(owner);
        message.setMsgType(SysMessage.TYPE_SYSTEM);
        message.setTitle(title);
        message.setContent(content);
        message.setLink("/my/listings");
        message.setIsRead(0);
        messageMapper.insert(message);
    }

    private List<AdminListingVO> toVOList(List<Listing> rows) {
        if (rows.isEmpty()) return List.of();
        List<Long> assetIds = rows.stream().map(Listing::getAssetId).filter(Objects::nonNull).distinct().toList();
        Map<Long, Asset> assetMap = new HashMap<>();
        if (!assetIds.isEmpty()) {
            for (Asset asset : assetMapper.selectBatchIds(assetIds)) {
                assetMap.put(asset.getId(), asset);
            }
        }
        List<Long> ownerIds = rows.stream().map(Listing::getOwnerAccountId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, String> ownerNames = new HashMap<>();
        Map<Long, SysUser> owners = new HashMap<>();
        if (!ownerIds.isEmpty()) {
            for (SysUser user : userMapper.selectBatchIds(ownerIds)) {
                owners.put(user.getId(), user);
                ownerNames.put(user.getId(),
                        notBlank(user.getCompany()) ? user.getCompany() : user.getNickname());
            }
        }
        List<AdminListingVO> result = new ArrayList<>(rows.size());
        for (Listing row : rows) {
            Asset asset = assetMap.get(row.getAssetId());
            Long owner = row.getOwnerAccountId();
            String ownerName = owner == null || PLATFORM_ACCOUNT_ID.equals(owner)
                    ? "平台运营"
                    : ownerNames.getOrDefault(owner, "企业发布");
            result.add(AdminListingVO.from(row, ownerName, ownerKind(row, owners.get(owner)),
                    asset == null ? null : AssetVO.fromAdmin(asset, objectMapper)));
        }
        return result;
    }

    /**
     * 发布主体判定：**必须由服务端给结论**。
     *
     * <p>前端原先靠"在账号列表里找 ownerAccountId，找不到就当平台自营"，
     * 企业资产必须按服务端下发的 ownerKind 判定，不能从账号名单猜测。
     * 这里按「是否平台账号 → 是否委托 → 账号类型」判定，前端拿到 ownerKind 直接用。
     */
    private String ownerKind(Listing l, SysUser owner) {
        if ("CONSIGNMENT".equals(l.getPublishSource())) return "CONSIGNMENT";
        Long id = l.getOwnerAccountId();
        if (id == null || PLATFORM_ACCOUNT_ID.equals(id)) return "PLATFORM";
        if (owner == null) return "USER";
        return "ENTERPRISE".equals(owner.getUserType()) ? "ENTERPRISE" : "USER";
    }

    private Long currentAccountId() {
        AdminPrincipal principal = AuthContext.get();
        return principal == null ? null : principal.accountId();
    }

    private String writeJson(List<String> values) {
        if (values == null || values.isEmpty()) return null;
        try {
            return objectMapper.writeValueAsString(values);
        } catch (Exception e) {
            throw BusinessException.badRequest("图片 / 材料数据格式不正确");
        }
    }

    private LocalDateTime parse(String text) {
        if (!notBlank(text)) return null;
        String value = text.trim();
        try {
            return value.length() <= 10
                    ? LocalDate.parse(value).atStartOfDay()
                    : LocalDateTime.parse(value, DATE_TIME);
        } catch (Exception e) {
            throw BusinessException.badRequest("时间格式不正确，应为 yyyy-MM-dd HH:mm:ss");
        }
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String blankToNull(String value) {
        return notBlank(value) ? value.trim() : null;
    }
}
