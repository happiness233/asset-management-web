package com.asset.module.auction.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.auction.dto.AuctionDtos;
import com.asset.module.auction.entity.AuctionResult;
import com.asset.module.auction.entity.AuctionSession;
import com.asset.module.auction.entity.AuctionSignup;
import com.asset.module.auction.mapper.AuctionResultMapper;
import com.asset.module.auction.mapper.AuctionSessionMapper;
import com.asset.module.auction.mapper.AuctionSignupMapper;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.message.entity.SysMessage;
import com.asset.module.message.mapper.SysMessageMapper;
import com.asset.module.portal.entity.Asset;
import com.asset.module.portal.entity.Listing;
import com.asset.module.portal.mapper.AssetMapper;
import com.asset.module.portal.mapper.ListingMapper;
import com.asset.security.AdminPrincipal;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.admin.service.AuditActions;
import com.asset.module.admin.service.AuditTarget;
import com.asset.security.AuthContext;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.Set;

/**
 * 法拍是独立领域，不复用「出售 / 招商」的线索与成交链路。
 *
 * <p>本公司持司法拍卖辅助机构资质，只做公告展示、看样、报名登记与资格初核、
 * 凭证归集、依裁定书录入结果；**不代收资金、不组织竞价、不确定买受人、不裁定成交**。
 * 所以本服务里绝不会出现：写 lead、把 listing 改为 LOCKED/DEALT、调用标记成交接口。
 */
@Service
public class AuctionService {

    private static final Logger log = LoggerFactory.getLogger(AuctionService.class);

    private final AuctionSessionMapper sessionMapper;
    private final AuctionSignupMapper signupMapper;
    private final AuctionResultMapper resultMapper;
    private final ListingMapper listingMapper;
    private final AssetMapper assetMapper;
    private final SysUserMapper userMapper;
    private final SysMessageMapper messageMapper;
    private final JdbcTemplate jdbc;
    private final AdminOperationLogger operationLogger;

    public AuctionService(AuctionSessionMapper sessionMapper,
                          AuctionSignupMapper signupMapper,
                          AuctionResultMapper resultMapper,
                          ListingMapper listingMapper,
                          AssetMapper assetMapper,
                          SysUserMapper userMapper,
                          SysMessageMapper messageMapper,
                          JdbcTemplate jdbc,
                          AdminOperationLogger operationLogger) {
        this.sessionMapper = sessionMapper;
        this.signupMapper = signupMapper;
        this.resultMapper = resultMapper;
        this.listingMapper = listingMapper;
        this.assetMapper = assetMapper;
        this.userMapper = userMapper;
        this.messageMapper = messageMapper;
        this.jdbc = jdbc;
        this.operationLogger = operationLogger;
    }

    // ------------------------------------------------------------------
    //  场次
    // ------------------------------------------------------------------

    /**
     * 场次列表（前台 / 后台共用）。
     *
     * <p>兼容历史数据：法拍 listing 存在但还没建 session 时，按 listing 上的法拍字段补建一条
     * （listing_foreclosure 是法拍扩展事实源），避免出现"大厅看得到公告、场次页查不到"。
     */
    public List<AuctionDtos.SessionVO> sessions(boolean includeDeleted) {
        ensureSessionsForForeclosureListings();
        List<AuctionSession> rows = sessionMapper.selectList(
                Wrappers.<AuctionSession>lambdaQuery().orderByDesc(AuctionSession::getAuctionTime));

        // 同一标的（listing）只出一张卡：取 round 最大的最新轮次。
        // 历史轮次不单独成卡，改由 SessionVO.history 在详情里展示流拍/成交轨迹。
        java.util.Map<Long, AuctionSession> latestByListing = new java.util.LinkedHashMap<>();
        for (AuctionSession s : rows) {
            if (!includeDeleted && s.getDeleted() != null && s.getDeleted() == 1) continue;
            AuctionSession cur = latestByListing.get(s.getListingId());
            if (cur == null || (s.getRound() == null ? 0 : s.getRound()) > (cur.getRound() == null ? 0 : cur.getRound())) {
                latestByListing.put(s.getListingId(), s);
            }
        }

        List<AuctionDtos.SessionVO> result = new ArrayList<>();
        for (AuctionSession s : latestByListing.values()) {
            AuctionDtos.SessionVO vo = toSessionVO(s);
            if (vo != null) result.add(vo);
        }
        result.sort((a, b) -> {
            LocalDateTime ta = a.auctionTime(), tb = b.auctionTime();
            if (ta == null) return tb == null ? 0 : 1;
            if (tb == null) return -1;
            return tb.compareTo(ta);
        });
        return result;
    }

    public AuctionDtos.SessionVO session(Long id) {
        ensureSessionsForForeclosureListings();
        AuctionSession s = id == null ? null : sessionMapper.selectById(id);
        return s == null ? null : toSessionVO(s);
    }

    public AuctionDtos.SessionVO sessionByListing(Long listingId) {
        ensureSessionsForForeclosureListings();
        AuctionSession s = sessionMapper.selectOne(Wrappers.<AuctionSession>lambdaQuery()
                .eq(AuctionSession::getListingId, listingId)
                .orderByDesc(AuctionSession::getId).last("LIMIT 1"));
        return s == null ? null : toSessionVO(s);
    }

    /** 由后台「新建法拍场次」(saveListing 中 publishType=FORECLOSURE) 调用 */
    @Transactional
    public void createSessionForListing(Listing listing) {
        if (listing == null || !"FORECLOSURE".equals(listing.getPublishType())) return;
        if (listing.getStartPrice() == null || listing.getDeposit() == null) {
            throw BusinessException.badRequest("法拍场次必须填写起拍价与保证金");
        }
        if (listing.getSignupStart() == null || listing.getSignupEnd() == null
                || listing.getAuctionTime() == null) {
            throw BusinessException.badRequest("法拍场次必须填写报名开始、报名截止与开拍时间");
        }
        if (!listing.getSignupStart().isBefore(listing.getSignupEnd())
                || listing.getSignupEnd().isAfter(listing.getAuctionTime())) {
            throw BusinessException.badRequest("报名截止必须晚于报名开始、且不晚于开拍时间");
        }
        if (listing.getDeposit().compareTo(java.math.BigDecimal.ZERO) <= 0
                || listing.getDeposit().compareTo(listing.getStartPrice()) >= 0) {
            throw BusinessException.badRequest("保证金必须大于 0 且小于起拍价");
        }
        if (!notBlank(listing.getCourtName()) || !notBlank(listing.getCaseNo())) {
            throw BusinessException.badRequest("法拍场次必须填写处置法院与案号");
        }
        upsertForeclosureExt(listing);
        AuctionSession exists = sessionMapper.selectOne(Wrappers.<AuctionSession>lambdaQuery()
                .eq(AuctionSession::getListingId, listing.getId())
                .orderByDesc(AuctionSession::getId).last("LIMIT 1"));
        if (exists != null) {
            // 编辑发布时同步场次，避免"改了公告时间、场次还是旧的"
            exists.setStartPrice(listing.getStartPrice());
            exists.setDeposit(listing.getDeposit());
            exists.setSignupStart(listing.getSignupStart());
            exists.setSignupEnd(listing.getSignupEnd());
            exists.setAuctionTime(listing.getAuctionTime());
            exists.setCourtName(listing.getCourtName());
            exists.setCaseNo(listing.getCaseNo());
            sessionMapper.updateById(exists);
            return;
        }
        AuctionSession s = new AuctionSession();
        s.setListingId(listing.getId());
        s.setRound(1);
        s.setStartPrice(listing.getStartPrice());
        s.setDeposit(listing.getDeposit());
        s.setSignupStart(listing.getSignupStart());
        s.setSignupEnd(listing.getSignupEnd());
        s.setAuctionTime(listing.getAuctionTime());
        s.setCourtName(listing.getCourtName());
        s.setCaseNo(listing.getCaseNo());
        s.setStatus("ANNOUNCED");
        s.setDeleted(0);
        sessionMapper.insert(s);
        log.info("法拍发布 {} 已生成场次 {}", listing.getId(), s.getId());
    }

    private void ensureSessionsForForeclosureListings() {
        List<Listing> listings = listingMapper.selectList(Wrappers.<Listing>lambdaQuery()
                .eq(Listing::getPublishType, "FORECLOSURE"));
        // 用含软删的查询：撤回作废后 listing 仍有历史场次，绝不能自动补建新场次，
        // 否则用户删除后卡片又冒出来，看起来像"删除无效"。
        List<Long> withSession = sessionMapper.selectAllListingIds();
        for (Listing l : listings) {
            if (withSession.contains(l.getId())) continue;
            if (l.getStartPrice() == null || l.getSignupStart() == null
                    || l.getSignupEnd() == null || l.getAuctionTime() == null) continue;
            try {
                createSessionForListing(l);
            } catch (Exception e) {
                log.warn("法拍发布 {} 补建场次失败：{}", l.getId(), e.getMessage());
            }
        }
    }

    private void upsertForeclosureExt(Listing l) {
        jdbc.update("INSERT INTO listing_foreclosure"
                        + " (listing_id,start_price,deposit,signup_start,signup_end,auction_time,court_name,case_no,announcement_url,round)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?)"
                        + " ON DUPLICATE KEY UPDATE start_price=VALUES(start_price), deposit=VALUES(deposit),"
                        + " signup_start=VALUES(signup_start), signup_end=VALUES(signup_end),"
                        + " auction_time=VALUES(auction_time), court_name=VALUES(court_name),"
                        + " case_no=VALUES(case_no), announcement_url=VALUES(announcement_url)",
                l.getId(), l.getStartPrice(), l.getDeposit(), l.getSignupStart(), l.getSignupEnd(),
                l.getAuctionTime(), l.getCourtName(), l.getCaseNo(), l.getAnnouncementSource(), 1);
    }

    /**
     * 同一标的（listing）下的历史轮次摘要，按轮次升序。
     * 用于详情页展示「第1轮流拍 → 第2轮流拍 → …」轨迹，不改数据模型（每轮仍是独立 session 行）。
     */
    private java.util.List<AuctionDtos.HistoryVO> historyOf(Long listingId) {
        if (listingId == null) return java.util.List.of();
        java.util.List<AuctionSession> rounds = sessionMapper.selectList(
                Wrappers.<AuctionSession>lambdaQuery()
                        .eq(AuctionSession::getListingId, listingId)
                        .orderByAsc(AuctionSession::getRound));
        java.util.List<AuctionDtos.HistoryVO> out = new java.util.ArrayList<>();
        for (AuctionSession r : rounds) {
            AuctionResult ar = resultMapper.selectById(r.getId());
            out.add(new AuctionDtos.HistoryVO(
                    r.getId(), r.getRound(),
                    ar == null ? null : ar.getOutcome(),
                    ar == null ? null : ar.getDealPrice(),
                    r.getAuctionTime(),
                    ar == null ? null : ar.getConfirmedAt()));
        }
        return out;
    }

    private AuctionDtos.SessionVO toSessionVO(AuctionSession s) {
        Listing listing = listingMapper.selectById(s.getListingId());
        if (listing == null) return null;
        Asset asset = assetMapper.selectById(listing.getAssetId());
        AuctionResult r = resultMapper.selectById(s.getId());
        long signupCount = signupMapper.selectCount(Wrappers.<AuctionSignup>lambdaQuery()
                .eq(AuctionSignup::getSessionId, s.getId())
                .ne(AuctionSignup::getSignupStatus, "CANCELED"));
        String status = r != null ? "ENDED" : deriveStatus(s);
        return new AuctionDtos.SessionVO(
                s.getId(), s.getListingId(), listing.getTitle(), s.getRound(),
                s.getStartPrice(), s.getDeposit(), s.getEvaluationPrice(), s.getBidIncrement(),
                s.getSignupStart(), s.getSignupEnd(), s.getAuctionTime(),
                s.getCourtName(), s.getCaseNo(), s.getAnnouncementUrl(),
                listing.getEntrustNo(), listing.getAnnouncementSource(),
                r == null ? s.getRulingUrl() : r.getRulingUrl(),
                status, s.getCreatedAt(),
                s.getDeleted() != null && s.getDeleted() == 1, s.getDeletedAt(), s.getDeleteReason(),
                asset == null ? null : asset.getCoverUrl(),
                signupCount, "SIGNUP_OPEN".equals(status),
                r == null ? null : new AuctionDtos.ResultVO(
                        r.getSessionId(), r.getOutcome(), r.getDealPrice(), r.getBuyerSignupId(),
                        r.getRulingUrl(), r.getConfirmedBy() == null ? null : String.valueOf(r.getConfirmedBy()),
                        r.getConfirmedAt()),
                historyOf(s.getListingId()));
    }

    /** 状态由时间窗实时推导，不靠定时器改库 */
    private String deriveStatus(AuctionSession s) {
        LocalDateTime now = LocalDateTime.now();
        if (s.getSignupStart() != null && now.isBefore(s.getSignupStart())) return "ANNOUNCED";
        if (s.getSignupEnd() != null && now.isBefore(s.getSignupEnd())) return "SIGNUP_OPEN";
        if (s.getAuctionTime() != null && now.isBefore(s.getAuctionTime())) return "SIGNUP_CLOSED";
        return "AUCTION_ONGOING";
    }

    // ------------------------------------------------------------------
    //  报名
    // ------------------------------------------------------------------

    public List<AuctionDtos.SignupVO> mySignups(Long userId) {
        return toSignupVOList(signupMapper.selectList(Wrappers.<AuctionSignup>lambdaQuery()
                .eq(AuctionSignup::getUserId, userId)
                .orderByDesc(AuctionSignup::getCreatedAt)));
    }

    public List<AuctionDtos.SignupVO> adminSignups(Long sessionId) {
        var wrapper = Wrappers.<AuctionSignup>lambdaQuery();
        if (sessionId != null) wrapper.eq(AuctionSignup::getSessionId, sessionId);
        wrapper.orderByAsc(AuctionSignup::getCreatedAt);
        return toSignupVOList(signupMapper.selectList(wrapper));
    }

    /** 报名登记：只做资格登记，不写 lead、不锁定任何资产 */
    @Transactional
    public AuctionDtos.SignupVO submit(Long userId, AuctionDtos.SignupForm form) {
        SysUser user = userId == null ? null : userMapper.selectById(userId);
        if (user == null) throw BusinessException.unauthorized("请先登录后再报名参拍");
        if (!"APPROVED".equals(user.getIdentityStatus())) {
            throw BusinessException.badRequest("请先在「认证中心」完成实名认证，再报名参拍");
        }
        AuctionSession session = form.sessionId() == null ? null : sessionMapper.selectById(form.sessionId());
        if (session == null || (session.getDeleted() != null && session.getDeleted() == 1)) {
            throw BusinessException.notFound("拍卖场次不存在");
        }
        if (!"SIGNUP_OPEN".equals(deriveStatus(session))
                || resultMapper.selectById(session.getId()) != null) {
            throw BusinessException.badRequest("当前不在报名时间内，无法报名");
        }
        if (!notBlank(form.realName()) || !notBlank(form.phone()) || !notBlank(form.idCard())) {
            throw BusinessException.badRequest("请填写真实姓名、联系电话与证件号");
        }
        Long dup = signupMapper.selectCount(Wrappers.<AuctionSignup>lambdaQuery()
                .eq(AuctionSignup::getSessionId, session.getId())
                .eq(AuctionSignup::getUserId, userId)
                .ne(AuctionSignup::getSignupStatus, "CANCELED"));
        if (dup != null && dup > 0) {
            throw BusinessException.badRequest("你已报名该场次，请勿重复提交");
        }
        Listing listing = listingMapper.selectById(session.getListingId());

        AuctionSignup s = new AuctionSignup();
        s.setSignupNo("BM" + System.currentTimeMillis() + String.format("%03d", (int) (Math.random() * 1000)));
        s.setSessionId(session.getId());
        s.setListingId(session.getListingId());
        s.setAssetId(listing == null ? null : listing.getAssetId());
        s.setUserId(userId);
        s.setRealName(form.realName().trim());
        s.setPhone(form.phone().trim());
        // 前台与后台都只见脱敏值：报名登记不收集完整证件号
        s.setIdCard(maskIdCard(form.idCard()));
        s.setCompany(form.company());
        s.setDepositPaid(0);
        s.setSignupStatus("PENDING");
        s.setRemark(form.remark());
        s.setDeleted(0);
        signupMapper.insert(s);
        pushMessage(userId, "法拍报名已登记",
                "报名号 " + s.getSignupNo() + " 已登记，平台将进行资格初核，结果会另行通知。",
                "/my/auction-signups");
        return toSignupVO(s);
    }

    /** 资格初核：通过后发放竞买号，驳回必填原因 */
    @Transactional
    public void reviewSignup(Long id, boolean approved, String remark) {
        AuctionSignup s = requireSignup(id);
        if (!"PENDING".equals(s.getSignupStatus())) {
            throw BusinessException.badRequest("该报名已处理过，请勿重复审核");
        }
        if (!approved && !notBlank(remark)) {
            throw BusinessException.badRequest("驳回必须说明原因，报名人需要知道该补什么");
        }
        AdminPrincipal me = AuthContext.get();
        signupMapper.update(null, Wrappers.<AuctionSignup>lambdaUpdate()
                .eq(AuctionSignup::getId, id)
                .set(AuctionSignup::getSignupStatus, approved ? "APPROVED" : "REJECTED")
                .set(AuctionSignup::getReviewRemark, approved ? null : remark.trim())
                .set(AuctionSignup::getReviewerId, me == null ? null : me.accountId())
                .set(AuctionSignup::getPreCheckBy, me == null ? null : me.username())
                .set(AuctionSignup::getBidderNo, approved ? "JM" + s.getId() : null)
                .set(AuctionSignup::getReviewedAt, LocalDateTime.now()));
        pushMessage(s.getUserId(), approved ? "法拍报名资格已通过" : "法拍报名资格未通过",
                approved
                        ? "报名号 " + s.getSignupNo() + " 资格初核通过，竞买号 JM" + s.getId() + "。"
                        : "报名号 " + s.getSignupNo() + " 未通过资格初核，原因：" + remark.trim() + "。",
                "/my/auction-signups");
        operationLogger.entry(me, "法拍", AuditActions.REVIEW_AUCTION_SIGNUP)
                .target(AuditTarget.AUCTION_SIGNUP, s.getSignupNo())
                .detail((approved ? "资格初核通过，发放竞买号 JM" + s.getId()
                        : "资格初核驳回，原因：" + remark.trim())
                        + (s.getRealName() == null ? "" : "；报名人：" + s.getRealName()))
                .diff("待初核", approved ? "已通过" : "已驳回")
                .write();
    }

    /**
     * 用户取消报名：仅本人、且报名仍在初核阶段（PENDING/APPROVED）可取消费格。
     *
     * <p>铁律：
     * <ul>
     *   <li>归属只认 token：条件带 user_id，改不到别人的报名；</li>
     *   <li>用条件更新（WHERE status IN），0 行即已被审核/取消，防并发；</li>
     *   <li>必须在报名截止前：开拍后不可取消；已有结果不可取消；</li>
     *   <li>取消后允许重新报名（submit 的防重查询已排除 CANCELED）。</li>
     * </ul>
     */
    @Transactional
    public void cancelSignup(Long userId, Long signupId) {
        AuctionSignup s = signupId == null ? null : signupMapper.selectById(signupId);
        if (s == null) throw BusinessException.notFound("报名记录不存在");
        if (!userId.equals(s.getUserId())) {
            throw BusinessException.forbidden("只能取消本人的报名");
        }
        if (!"PENDING".equals(s.getSignupStatus()) && !"APPROVED".equals(s.getSignupStatus())) {
            // 幂等：已取消的直接返回，不报错（前端二次点击/重复提交友好）
            if ("CANCELED".equals(s.getSignupStatus())) return;
            throw BusinessException.badRequest("该报名已处理，无法取消");
        }
        AuctionSession session = sessionMapper.selectById(s.getSessionId());
        if (session == null || (session.getDeleted() != null && session.getDeleted() == 1)) {
            throw BusinessException.badRequest("场次已不存在，无法取消报名");
        }
        if (!"SIGNUP_OPEN".equals(deriveStatus(session))
                || resultMapper.selectById(session.getId()) != null) {
            throw BusinessException.badRequest("报名已截止或场次已结束，无法取消");
        }
        int rows = signupMapper.update(null, Wrappers.<AuctionSignup>lambdaUpdate()
                .eq(AuctionSignup::getId, signupId)
                .eq(AuctionSignup::getUserId, userId)
                .in(AuctionSignup::getSignupStatus, "PENDING", "APPROVED")
                .set(AuctionSignup::getSignupStatus, "CANCELED")
                .set(AuctionSignup::getBidderNo, null));
        if (rows == 0) {
            // 并发下状态已被审核/取消，按幂等处理
            return;
        }
        pushMessage(userId, "法拍报名已取消",
                "报名号 " + s.getSignupNo() + " 已取消，如需参拍请在报名截止前重新报名。",
                "/my/auction-signups");
    }

    // ------------------------------------------------------------------
    //  结果与场次管理
    // ------------------------------------------------------------------

    /**
     * 依法院裁定录入结果。**只写 auction_result 与场次状态，绝不改 listing.status 为 DEALT**，
     * 也不调用任何成交/锁定接口——法拍的结果由法院裁定，不由平台裁定。
     */
    @Transactional
    public void recordResult(Long sessionId, AuctionDtos.ResultRequest req) {
        AuctionSession s = requireSession(sessionId);
        if (resultMapper.selectById(sessionId) != null) {
            throw BusinessException.badRequest("该场次已录入结果，如需更正请联系系统管理员");
        }
        String outcome = req.outcome() == null ? "" : req.outcome().toUpperCase();
        if (!Set.of("SOLD", "UNSOLD", "WITHDRAWN").contains(outcome)) {
            throw BusinessException.badRequest("结果只能为成交 / 流拍 / 撤回");
        }
        if ("SOLD".equals(outcome) && req.dealPrice() == null) {
            throw BusinessException.badRequest("裁定成交必须填写成交价");
        }
        AdminPrincipal me = AuthContext.get();
        AuctionResult r = new AuctionResult();
        r.setSessionId(sessionId);
        r.setOutcome(outcome);
        r.setDealPrice(req.dealPrice());
        r.setBuyerSignupId(req.buyerSignupId());
        r.setRulingUrl(req.rulingUrl());
        r.setConfirmedBy(me == null ? null : me.accountId());
        r.setConfirmedAt(LocalDateTime.now());
        resultMapper.insert(r);
        sessionMapper.update(null, Wrappers.<AuctionSession>lambdaUpdate()
                .eq(AuctionSession::getId, sessionId)
                .set(AuctionSession::getStatus, "ENDED")
                .set(AuctionSession::getRulingUrl, req.rulingUrl()));
        log.info("场次 {} 录入法院裁定结果 {}", sessionId, outcome);
        operationLogger.entry(me, "法拍", AuditActions.AUCTION_RESULT)
                .target(AuditTarget.AUCTION_SESSION, sessionLabel(s))
                .detail("录入法院裁定：" + outcomeLabel(outcome)
                        + (req.dealPrice() == null ? "" : "，成交价 " + req.dealPrice() + " 元")
                        + (req.rulingUrl() == null || req.rulingUrl().isBlank() ? "" : "，裁定书已上传"))
                .diff("进行中/待录入结果", outcomeLabel(outcome) + "（场次结束）")
                .write();
    }

    /** 流拍后重新开拍：新建下一轮场次，原结果与报名不迁移 */
    @Transactional
    public AuctionDtos.SessionVO reopen(Long sessionId) {
        AuctionSession old = requireSession(sessionId);
        AuctionResult r = resultMapper.selectById(sessionId);
        if (r == null || !"UNSOLD".equals(r.getOutcome())) {
            throw BusinessException.badRequest("只有流拍场次可以重新开拍");
        }
        AuctionSession next = new AuctionSession();
        next.setListingId(old.getListingId());
        next.setRound((old.getRound() == null ? 1 : old.getRound()) + 1);
        next.setStartPrice(old.getStartPrice());
        next.setDeposit(old.getDeposit());
        next.setEvaluationPrice(old.getEvaluationPrice());
        next.setBidIncrement(old.getBidIncrement());
        next.setSignupStart(LocalDateTime.now());
        next.setSignupEnd(old.getAuctionTime().plusDays(14));
        next.setAuctionTime(old.getAuctionTime().plusDays(16));
        next.setCourtName(old.getCourtName());
        next.setCaseNo(old.getCaseNo());
        next.setAnnouncementUrl(old.getAnnouncementUrl());
        next.setStatus("SIGNUP_OPEN");
        next.setDeleted(0);
        sessionMapper.insert(next);
        operationLogger.entry(AuthContext.get(), "法拍", AuditActions.REOPEN_AUCTION)
                .target(AuditTarget.AUCTION_SESSION, sessionLabel(old))
                .detail("流拍后重新开拍，生成第 " + next.getRound() + " 轮场次（ID " + next.getId()
                        + "），原报名不迁移")
                .diff("第 " + old.getRound() + " 轮流拍", "第 " + next.getRound() + " 轮报名中")
                .write();
        return toSessionVO(next);
    }

    /** 只有法院裁定「撤回」的场次可以作废（流拍走重新开拍，成交记录不可删） */
    @Transactional
    public void deleteSession(Long sessionId, String reason) {
        AuctionSession s = requireSession(sessionId);
        AuctionResult r = resultMapper.selectById(sessionId);
        if (r == null || !"WITHDRAWN".equals(r.getOutcome())) {
            throw BusinessException.badRequest("只有法院裁定「撤回」的场次可以删除；流拍请重新开拍，成交记录不可删除");
        }
        // 法院撤回裁定意味着整个标的结束：同 listing 的所有轮次一并作废，
        // 避免删掉最新轮后旧轮次（如更早的流拍）又被聚合列表露出来，看着像"删除无效"。
        String deleteReason = notBlank(reason) ? reason.trim() : "法院撤回";
        sessionMapper.update(null, Wrappers.<AuctionSession>lambdaUpdate()
                .eq(AuctionSession::getListingId, s.getListingId())
                .eq(AuctionSession::getDeleted, 0)
                .set(AuctionSession::getDeleted, 1)
                .set(AuctionSession::getDeletedAt, LocalDateTime.now())
                .set(AuctionSession::getDeleteReason, deleteReason));

        // 标的联动关闭：法拍的关闭走场次管理（不走资产关闭接口，见 assertCanPublish）。
        // 只作废场次而留下 PUBLISHED 的 listing，会让撤回标的仍挂在首页统计、
        // 精选资产、资产大厅与法拍页——用户看来就是"删了还在"。法拍不进 DEALT，
        // 这里用 CLOSED 终态并写 closed_at，前台可见状态集合不含 CLOSED，自然下架。
        Listing listing = listingMapper.selectById(s.getListingId());
        if (listing != null && !"CLOSED".equals(listing.getStatus())) {
            listingMapper.update(null, Wrappers.<Listing>lambdaUpdate()
                    .eq(Listing::getId, listing.getId())
                    .set(Listing::getStatus, "CLOSED")
                    .set(Listing::getClosedAt, LocalDateTime.now()));
        }

        operationLogger.entry(AuthContext.get(), "法拍", AuditActions.DELETE_AUCTION)
                .target(AuditTarget.AUCTION_SESSION, sessionLabel(s))
                .detail("作废场次并关闭法拍标的（法院裁定撤回）"
                        + (notBlank(reason) ? "；原因：" + reason.trim() : ""))
                .diff("已撤回 / 标的挂牌中", "已作废 / 标的已关闭")
                .write();
    }

    /** 场次展示名：标的标题 + 轮次，日志里能直接认出是哪一场 */
    private String sessionLabel(AuctionSession s) {
        if (s == null) return "法拍场次";
        String title = null;
        Listing listing = listingMapper.selectById(s.getListingId());
        if (listing != null) title = listing.getTitle();
        return (title == null ? "场次 " + s.getId() : title)
                + "（第 " + (s.getRound() == null ? 1 : s.getRound()) + " 轮）";
    }

    /** 裁定结果转人话 */
    private String outcomeLabel(String outcome) {
        if (outcome == null) return "未知";
        return switch (outcome) {
            case "SOLD" -> "成交";
            case "UNSOLD" -> "流拍";
            case "WITHDRAWN" -> "撤回";
            default -> outcome;
        };
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    private List<AuctionDtos.SignupVO> toSignupVOList(List<AuctionSignup> rows) {
        List<Long> ids = rows.stream().map(AuctionSignup::getReviewerId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, String> reviewers = new HashMap<>();
        if (!ids.isEmpty()) {
            for (SysUser u : userMapper.selectBatchIds(ids)) reviewers.put(u.getId(), u.getNickname());
        }
        List<AuctionDtos.SignupVO> result = new ArrayList<>(rows.size());
        for (AuctionSignup s : rows) {
            result.add(new AuctionDtos.SignupVO(
                    s.getId(), s.getSignupNo(), s.getSessionId(), s.getListingId(), s.getUserId(),
                    s.getRealName(), maskPhone(s.getPhone()), maskIdCard(s.getIdCard()), s.getCompany(),
                    s.getDepositPaid() != null && s.getDepositPaid() == 1, s.getBidderNo(),
                    s.getSignupStatus(), s.getReviewRemark(),
                    s.getReviewerId() == null ? null : reviewers.get(s.getReviewerId()),
                    s.getPreCheckBy(), s.getReviewedAt(), s.getRemark(), s.getCreatedAt()));
        }
        return result;
    }

    private AuctionDtos.SignupVO toSignupVO(AuctionSignup s) {
        return toSignupVOList(List.of(s)).get(0);
    }

    private AuctionSignup requireSignup(Long id) {
        AuctionSignup s = id == null ? null : signupMapper.selectById(id);
        if (s == null) throw BusinessException.notFound("报名记录不存在");
        return s;
    }

    private AuctionSession requireSession(Long id) {
        AuctionSession s = id == null ? null : sessionMapper.selectById(id);
        if (s == null) throw BusinessException.notFound("拍卖场次不存在");
        return s;
    }

    private void pushMessage(Long userId, String title, String content, String link) {
        SysMessage m = new SysMessage();
        m.setUserId(userId);
        m.setMsgType(SysMessage.TYPE_SYSTEM);
        m.setTitle(title);
        m.setContent(content);
        m.setLink(link);
        m.setIsRead(0);
        messageMapper.insert(m);
    }

    private static String maskIdCard(String value) {
        String s = value == null ? "" : value.trim().toUpperCase();
        return s.length() < 10 ? s : s.substring(0, 6) + "********" + s.substring(s.length() - 4);
    }

    /**
     * 报名列表/详情统一只下发脱敏手机号（前 3 后 4）。
     * 对已脱敏值幂等，避免历史数据重复打码；完整号不从任何报名接口下发。
     */
    private static String maskPhone(String value) {
        String s = value == null ? "" : value.trim();
        return s.length() < 7 ? s : s.substring(0, 3) + "****" + s.substring(s.length() - 4);
    }

    private static boolean notBlank(String v) {
        return v != null && !v.isBlank();
    }
}
