package com.asset.module.consign.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.admin.service.AuditActions;
import com.asset.module.admin.service.AuditTarget;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.cert.entity.IdentityVerify;
import com.asset.module.cert.mapper.IdentityVerifyMapper;
import com.asset.module.consign.dto.ConsignmentDtos;
import com.asset.module.consign.entity.Consignment;
import com.asset.module.consign.mapper.ConsignmentMapper;
import com.asset.module.message.entity.SysMessage;
import com.asset.module.message.mapper.SysMessageMapper;
import com.asset.module.notice.service.AdminNoticeService;
import com.asset.module.portal.entity.Asset;
import com.asset.module.portal.entity.Listing;
import com.asset.module.portal.mapper.AssetMapper;
import com.asset.module.portal.mapper.ListingMapper;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 个人委托：申请受理制的两段式流程。
 *
 * <p>状态机（不能跳步）：
 * <pre>
 *   APPLIED ──受理──> ACCEPTED ──补齐材料──> SUBMITTED ──核验通过──> PUBLISHED
 *      │                  │                     │
 *      └──不予受理──> APPLY_REJECTED          └──驳回──> REJECTED ──┐
 *                                                                  │
 *   任何进行中/已驳回 ──撤回──> WITHDRAWN ──3 天未再提交──> 自动删除 ◄┘
 * </pre>
 *
 * <p>三条硬规则：
 * <ol>
 *   <li><b>申请阶段不要求材料</b>：让用户先申请、平台先判断能不能接，再让他准备权属证明；</li>
 *   <li><b>个人不得自己生成 listing</b>：只有核验通过时由平台建发布，且复用同一资产编号；</li>
 *   <li><b>撤回 3 天内未再提交自动删除并告知</b>：仅保存修改不算再提交，不取消计时。</li>
 * </ol>
 */
@Service
public class ConsignmentService {

    private static final Logger log = LoggerFactory.getLogger(ConsignmentService.class);

    private static final Set<String> EDITABLE = Set.of(
            "APPLIED", "ACCEPTED", "WITHDRAWN", "REJECTED", "APPLY_REJECTED", "EXPIRED", "CLOSED");
    private static final Set<String> RESUBMITTABLE = Set.of(
            "ACCEPTED", "WITHDRAWN", "REJECTED", "EXPIRED", "CLOSED");
    private static final Set<String> WITHDRAWABLE = Set.of(
            "APPLIED", "ACCEPTED", "SUBMITTED", "REVIEWING", "PUBLISHED");
    private static final Set<String> REVIEWABLE = Set.of("SUBMITTED", "REVIEWING");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ConsignmentMapper consignmentMapper;
    private final SysUserMapper userMapper;
    private final IdentityVerifyMapper identityMapper;
    private final SysMessageMapper messageMapper;
    private final AssetMapper assetMapper;
    private final ListingMapper listingMapper;
    private final ObjectMapper json;
    private final AdminNoticeService noticeService;
    private final AdminOperationLogger operationLogger;

    public ConsignmentService(ConsignmentMapper consignmentMapper,
                              SysUserMapper userMapper,
                              IdentityVerifyMapper identityMapper,
                              SysMessageMapper messageMapper,
                              AssetMapper assetMapper,
                              ListingMapper listingMapper,
                              ObjectMapper json,
                              AdminNoticeService noticeService,
                              AdminOperationLogger operationLogger) {
        this.consignmentMapper = consignmentMapper;
        this.userMapper = userMapper;
        this.identityMapper = identityMapper;
        this.messageMapper = messageMapper;
        this.assetMapper = assetMapper;
        this.listingMapper = listingMapper;
        this.json = json;
        this.noticeService = noticeService;
        this.operationLogger = operationLogger;
    }

    // ------------------------------------------------------------------
    //  用户端
    // ------------------------------------------------------------------

    /** 我的委托（先做一次惰性清理：撤回超过 3 天且未再提交的自动删除） */
    public List<ConsignmentDtos.ConsignmentVO> mine(Long userId) {
        cleanupExpiredWithdrawn();
        List<Consignment> rows = consignmentMapper.selectList(Wrappers.<Consignment>lambdaQuery()
                .eq(Consignment::getUserId, userId)
                .orderByDesc(Consignment::getCreatedAt).orderByDesc(Consignment::getId));
        return toVOList(rows);
    }

    /** 新建申请：不要求材料，仅基础信息 */
    @Transactional
    public ConsignmentDtos.ConsignmentVO submit(Long userId, ConsignmentDtos.ConsignmentForm form) {
        SysUser user = requireUser(userId);
        assertBase(form);
        String assetCode = form.assetCode() == null ? "" : form.assetCode().trim();
        if (hasActive(userId, assetCode, null)) {
            throw BusinessException.badRequest("该资产已有生效中的申请或委托，不能重复提交");
        }
        IdentityVerify identity = identityMapper.selectOne(
                Wrappers.<IdentityVerify>lambdaQuery().eq(IdentityVerify::getUserId, userId));

        Consignment c = new Consignment();
        c.setConsignNo(nextNo());
        c.setUserId(userId);
        c.setOwnerName(notBlank(user.getRealName()) ? user.getRealName() : user.getNickname());
        c.setIdCardMasked(identity == null ? null : identity.getIdCardMasked());
        applyForm(c, form);
        c.setStatus("APPLIED");
        c.setSubmittedAt(LocalDateTime.now());
        c.setDeleted(0);
        consignmentMapper.insert(c);
        log.info("用户 {} 提交委托申请 {}（{}）", user.getUsername(), c.getConsignNo(), c.getTitle());
        notifyPending(c, "有新的委托申请", "请在「审核中心 → 个人委托」受理。");
        return toVO(c);
    }

    /**
     * 编辑 / 补材料 / 重新申请。
     *
     * <p>SAVE 只改内容不动状态与撤回计时（"仅保存修改不算再提交"）；
     * SUBMIT 要求已经受理，且权属证明与授权书齐全；REAPPLY 回到 APPLIED 重新开始受理。
     */
    @Transactional
    public ConsignmentDtos.ConsignmentVO update(Long userId, Long id,
                                                ConsignmentDtos.UpdateRequest req) {
        Consignment c = requireOwned(userId, id);
        String action = req.action() == null ? "SAVE" : req.action().toUpperCase();
        if (!EDITABLE.contains(c.getStatus())) {
            throw BusinessException.badRequest("当前状态不可编辑，请先撤回");
        }
        assertBase(req.form());
        applyForm(c, req.form());

        switch (action) {
            case "SUBMIT" -> {
                if (!RESUBMITTABLE.contains(c.getStatus())) {
                    throw BusinessException.badRequest("该申请尚未受理或已在审核中");
                }
                if (c.getOwnershipDocs() == null || c.getOwnershipDocs().isBlank()
                        || c.getOwnershipDocs().equals("[]") || !notBlank(c.getAuthorizationDoc())) {
                    throw BusinessException.badRequest("请补齐权属证明与委托授权书后再提交核验");
                }
                c.setStatus("SUBMITTED");
                c.setSubmittedAt(LocalDateTime.now());
                c.setWithdrawnAt(null);
                c.setReviewRemark(null);
                c.setApplyRemark(null);
            }
            case "REAPPLY" -> {
                c.setStatus("APPLIED");
                c.setWithdrawnAt(null);
                c.setApplyRemark(null);
                c.setReviewRemark(null);
            }
            case "SAVE" -> { /* 状态与撤回计时都不变 */ }
            default -> throw BusinessException.badRequest("不支持的编辑动作");
        }
        consignmentMapper.updateById(c);
        // 补材料提交后才进入平台核验队列（APPLIED 阶段在受理，不需要核验提醒）
        if ("SUBMITTED".equals(c.getStatus())) {
            notifyPending(c, "有委托材料待核验", "用户已补齐材料，请在「审核中心 → 个人委托」核验。");
        }
        return toVO(c);
    }

    /** 委托待办：走后台协同消息，不进用户端系统消息 */
    private void notifyPending(Consignment c, String title, String tail) {
        noticeService.push("CONSIGNMENT", title,
                "「" + (c.getTitle() == null ? c.getConsignNo() : c.getTitle()) + "」" + tail,
                "/admin/review-center", "ALL");
    }

    /** 撤回：已发布的要同时关掉挂牌，避免"委托撤了、资产还在卖" */
    @Transactional
    public void withdraw(Long userId, Long id) {
        Consignment c = requireOwned(userId, id);
        if (!WITHDRAWABLE.contains(c.getStatus())) {
            throw BusinessException.badRequest("当前状态不可撤回");
        }
        if ("PUBLISHED".equals(c.getStatus()) && c.getListingId() != null) {
            listingMapper.update(null, Wrappers.<Listing>lambdaUpdate()
                    .eq(Listing::getId, c.getListingId())
                    .set(Listing::getStatus, "CLOSED")
                    .set(Listing::getClosedAt, LocalDateTime.now()));
        }
        consignmentMapper.update(null, Wrappers.<Consignment>lambdaUpdate()
                .eq(Consignment::getId, id)
                .set(Consignment::getStatus, "WITHDRAWN")
                .set(Consignment::getWithdrawnAt, LocalDateTime.now()));
        pushMessage(userId, "委托已撤回",
                "委托单 " + c.getConsignNo() + " 已撤回。3 天内未重新提交将自动删除，请注意时效。",
                "/my/consignments");
    }

    @Transactional
    public void delete(Long userId, Long id) {
        Consignment c = requireOwned(userId, id);
        if (Set.of("SUBMITTED", "REVIEWING", "APPROVED", "PUBLISHED").contains(c.getStatus())) {
            throw BusinessException.badRequest("审核中或已上架的委托请先撤回再删除");
        }
        consignmentMapper.update(null, Wrappers.<Consignment>lambdaUpdate()
                .eq(Consignment::getId, id)
                .set(Consignment::getDeleted, 1)
                .set(Consignment::getDeletedAt, LocalDateTime.now()));
    }

    // ------------------------------------------------------------------
    //  后台
    // ------------------------------------------------------------------

    public List<ConsignmentDtos.ConsignmentVO> adminList(String status) {
        cleanupExpiredWithdrawn();
        LambdaQueryWrapper<Consignment> wrapper = Wrappers.<Consignment>lambdaQuery();
        if (notBlank(status)) wrapper.eq(Consignment::getStatus, status);
        wrapper.orderByAsc(Consignment::getCreatedAt);
        return toVOList(consignmentMapper.selectList(wrapper));
    }

    /** 受理（第一段）：APPLIED → ACCEPTED / APPLY_REJECTED */
    @Transactional
    public void accept(Long id, boolean approved, String remark) {
        Consignment c = require(id);
        if (!"APPLIED".equals(c.getStatus())) {
            throw BusinessException.badRequest("该申请已受理，不能重复处理");
        }
        if (!approved && !notBlank(remark)) {
            throw BusinessException.badRequest("不予受理必须说明原因，用户需要知道该怎么调整");
        }
        consignmentMapper.update(null, Wrappers.<Consignment>lambdaUpdate()
                .eq(Consignment::getId, id)
                .set(Consignment::getStatus, approved ? "ACCEPTED" : "APPLY_REJECTED")
                .set(Consignment::getAcceptedAt, LocalDateTime.now())
                .set(Consignment::getApplyRemark, approved ? null : remark.trim()));
        pushMessage(c.getUserId(), approved ? "委托申请已受理" : "委托申请未予受理",
                approved
                        ? "委托单 " + c.getConsignNo() + " 已受理，请补齐权属证明与委托授权书后提交核验。"
                        : "委托单 " + c.getConsignNo() + " 未予受理，原因：" + remark.trim() + "。",
                "/my/consignments");
        operationLogger.entry(AuthContext.get(), "个人委托", AuditActions.CONSIGN_ACCEPT)
                .target(AuditTarget.CONSIGNMENT, c.getConsignNo())
                .detail(approved ? "受理委托申请" : "不予受理，原因：" + remark.trim())
                .diff("待受理", approved ? "已受理（待提交材料）" : "不予受理")
                .write();
    }

    /** 核验（第二段）：通过则**由平台生成发布**，驳回则退回可编辑 */
    @Transactional
    public void review(Long id, boolean approved, String remark) {
        Consignment c = require(id);
        if (!REVIEWABLE.contains(c.getStatus())) {
            throw BusinessException.badRequest("该委托当前不在待核验状态");
        }
        if (!approved && !notBlank(remark)) {
            throw BusinessException.badRequest("驳回必须说明原因，用户需要知道该怎么改");
        }
        LocalDateTime now = LocalDateTime.now();
        Long listingId = c.getListingId();
        if (approved) {
            listingId = ensurePublishedListing(c, now);
        }
        consignmentMapper.update(null, Wrappers.<Consignment>lambdaUpdate()
                .eq(Consignment::getId, id)
                .set(Consignment::getStatus, approved ? "PUBLISHED" : "REJECTED")
                .set(Consignment::getListingId, listingId)
                .set(Consignment::getReviewRemark, approved ? null : remark.trim())
                .set(Consignment::getReviewerId, currentAccountId())
                .set(Consignment::getReviewedAt, now)
                .set(Consignment::getPublishedAt, approved ? now : null));
        pushMessage(c.getUserId(), approved ? "委托资产已核验上架" : "委托资产核验未通过",
                approved
                        ? "委托单 " + c.getConsignNo() + " 已通过核验，平台已生成并上架发布。"
                        : "委托单 " + c.getConsignNo() + " 未通过核验，原因：" + remark.trim() + "。",
                "/my/consignments");
        operationLogger.entry(AuthContext.get(), "个人委托", AuditActions.REVIEW_CONSIGNMENT)
                .target(AuditTarget.CONSIGNMENT, c.getConsignNo())
                .detail(approved
                        ? "核验通过，平台生成发布" + (listingId != null ? "（挂牌 ID " + listingId + "）" : "")
                        : "核验驳回，原因：" + remark.trim())
                .diff(consignStatusLabel(c.getStatus()),
                        approved ? "已上架（平台代发）" : "核验驳回（退回可编辑）")
                .write();
    }

    /** 待办计数：待受理 + 待核验 */
    public long pendingCount() {
        return consignmentMapper.selectCount(Wrappers.<Consignment>lambdaQuery()
                .in(Consignment::getStatus, List.of("APPLIED", "SUBMITTED", "REVIEWING"))
                .eq(Consignment::getDeleted, 0));
    }

    /** 委托状态转人话：审计的「操作前后」要给人看，不能只写 APPLIED → ACCEPTED */
    private String consignStatusLabel(String status) {
        if (status == null) return "未知";
        return switch (status) {
            case "APPLIED" -> "待受理";
            case "ACCEPTED" -> "已受理（待提交材料）";
            case "APPLY_REJECTED" -> "不予受理";
            case "SUBMITTED" -> "待核验";
            case "REVIEWING" -> "核验中";
            case "PUBLISHED" -> "已上架";
            case "REJECTED" -> "核验驳回";
            case "WITHDRAWN" -> "已撤回";
            default -> status;
        };
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    /**
     * 核验通过时由平台生成发布（复用已生成的 listing，不重复建档）。
     *
     * <p>这是个人委托与企业自助发布最本质的区别：个人从头到尾没有调用过 saveListing。
     */
    private Long ensurePublishedListing(Consignment c, LocalDateTime now) {
        if (c.getListingId() != null) {
            Listing exists = listingMapper.selectById(c.getListingId());
            if (exists != null) {
                listingMapper.update(null, Wrappers.<Listing>lambdaUpdate()
                        .eq(Listing::getId, exists.getId())
                        .set(Listing::getStatus, "PUBLISHED")
                        .set(Listing::getPublishedAt, now));
                return exists.getId();
            }
        }
        Asset asset = new Asset();
        asset.setAssetCode(notBlank(c.getAssetCode()) ? c.getAssetCode() : "WT" + c.getConsignNo());
        asset.setName(c.getTitle());
        asset.setCategory(notBlank(c.getCategory()) ? c.getCategory() : "RESIDENTIAL");
        asset.setRegionPath(c.getRegionPath());
        asset.setAddress(c.getAddress());
        asset.setArea(c.getArea());
        asset.setOwnerName(c.getOwnerName());
        asset.setAttachments(c.getOwnershipDocs());
        asset.setOwnerAccountId(c.getUserId());
        asset.setStatus("ONLINE");
        asset.setDeleted(0);
        assetMapper.insert(asset);

        Listing listing = new Listing();
        listing.setAssetId(asset.getId());
        listing.setPublishType(c.getType());
        listing.setTitle(c.getTitle());
        listing.setPrice("SALE".equals(c.getType()) ? c.getExpectedPrice() : null);
        listing.setRentPrice("INVEST".equals(c.getType()) ? c.getExpectedRent() : null);
        listing.setPriceUnit("SALE".equals(c.getType()) ? "万元" : null);
        listing.setStatus("PUBLISHED");
        listing.setReviewStatus("APPROVED");
        listing.setOwnerAccountId(c.getUserId());
        listing.setPublishSource("CONSIGNMENT");
        listing.setPublishedAt(now);
        listing.setCreatedBy(currentAccountId());
        listingMapper.insert(listing);
        return listing.getId();
    }

    /**
     * 撤回满 3 天且未再提交的委托自动删除并告知。
     *
     * <p>既被「我的委托」列表惰性调用，也被定时任务调用，所以必须是 public 且**幂等**：
     * 查询条件只捞 `WITHDRAWN + withdrawn_at 超期 + deleted=0`，删过一次就不会再被捞到。
     *
     * @return 本轮实际删除条数
     */
    public int cleanupExpiredWithdrawn() {
        List<Consignment> expired = consignmentMapper.selectExpiredWithdrawn();
        int count = 0;
        for (Consignment c : expired) {
            consignmentMapper.update(null, Wrappers.<Consignment>lambdaUpdate()
                    .eq(Consignment::getId, c.getId())
                    .set(Consignment::getStatus, "CLOSED")
                    .set(Consignment::getDeleted, 1)
                    .set(Consignment::getDeletedAt, LocalDateTime.now()));
            pushMessage(c.getUserId(), "委托单已自动删除",
                    "委托单 " + c.getConsignNo() + " 撤回后 3 天内未重新提交，已按规则自动删除。",
                    "/my/consignments");
            log.info("委托 {} 撤回满 3 天未再提交，自动删除", c.getConsignNo());
            count += 1;
        }
        return count;
    }

    private boolean hasActive(Long userId, String assetCode, Long excludeId) {
        LambdaQueryWrapper<Consignment> wrapper = Wrappers.<Consignment>lambdaQuery()
                .eq(Consignment::getUserId, userId)
                .eq(Consignment::getAssetCode, assetCode)
                .in(Consignment::getStatus, List.of(
                        "APPLIED", "ACCEPTED", "SUBMITTED", "REVIEWING", "APPROVED",
                        "PUBLISHED", "WITHDRAWN"));
        if (excludeId != null) wrapper.ne(Consignment::getId, excludeId);
        return consignmentMapper.selectCount(wrapper) > 0;
    }

    private void assertBase(ConsignmentDtos.ConsignmentForm form) {
        if (form == null || !notBlank(form.title()) || !notBlank(form.address())) {
            throw BusinessException.badRequest("请填写资产名称与详细地址");
        }
        if (!Set.of("SALE", "INVEST").contains(form.type())) {
            throw BusinessException.badRequest("委托类型只能为出售或招商");
        }
        if (!notBlank(form.consignStart()) || !notBlank(form.consignEnd())) {
            throw BusinessException.badRequest("请选择委托期限");
        }
        LocalDateTime start = parse(form.consignStart());
        LocalDateTime end = parse(form.consignEnd());
        if (!end.isAfter(start)) {
            throw BusinessException.badRequest("委托结束时间必须晚于开始时间");
        }
    }

    private void applyForm(Consignment c, ConsignmentDtos.ConsignmentForm f) {
        c.setType(f.type());
        c.setTitle(f.title().trim());
        c.setAssetCode(notBlank(f.assetCode()) ? f.assetCode().trim() : "WT" + System.currentTimeMillis());
        c.setCategory(f.category());
        c.setRegionPath(f.regionPath());
        c.setAddress(f.address().trim());
        c.setArea(f.area());
        c.setExpectedPrice(f.expectedPrice());
        c.setExpectedRent(f.expectedRent());
        c.setOwnershipDocs(writeDocs(f.ownershipDocs()));
        // 这两列在 DDL 里是 NOT NULL 且无默认值：申请阶段没有材料也要写空串 / 空数组，
        // 不能插 NULL（严格模式下直接 1364）
        c.setAuthorizationDoc(notBlank(f.authorizationDoc()) ? f.authorizationDoc() : "");
        c.setHasCoOwner(Boolean.TRUE.equals(f.hasCoOwner()) ? 1 : 0);
        c.setCoOwnerConsent(f.coOwnerConsent());
        c.setConsignStart(parse(f.consignStart()));
        c.setConsignEnd(parse(f.consignEnd()));
        c.setRemark(f.remark());
    }

    private String writeDocs(List<String> docs) {
        if (docs == null || docs.isEmpty()) return "[]";
        try {
            return json.writeValueAsString(docs);
        } catch (Exception e) {
            throw BusinessException.badRequest("权属材料格式不正确");
        }
    }

    private List<ConsignmentDtos.ConsignmentVO> toVOList(List<Consignment> rows) {
        List<ConsignmentDtos.ConsignmentVO> result = new ArrayList<>(rows.size());
        for (Consignment c : rows) result.add(toVO(c));
        return result;
    }

    private ConsignmentDtos.ConsignmentVO toVO(Consignment c) {
        return new ConsignmentDtos.ConsignmentVO(
                c.getId(), c.getConsignNo(), c.getUserId(), c.getOwnerName(), c.getIdCardMasked(),
                c.getType(), c.getTitle(), c.getAssetCode(), c.getCategory(), c.getRegionPath(),
                c.getAddress(), c.getArea(), c.getExpectedPrice(), c.getExpectedRent(),
                ConsignmentDtos.parseDocs(c.getOwnershipDocs(), json), c.getAuthorizationDoc(),
                c.getHasCoOwner() != null && c.getHasCoOwner() == 1, c.getCoOwnerConsent(),
                c.getConsignStart(), c.getConsignEnd(), c.getStatus(), c.getListingId(),
                c.getReviewRemark(), null, c.getReviewedAt(), c.getAcceptedAt(), c.getApplyRemark(),
                c.getWithdrawnAt(), c.getDeletedAt(), c.getSubmittedAt(), c.getPublishedAt(),
                c.getCreatedAt(), c.getRemark());
    }

    private Consignment requireOwned(Long userId, Long id) {
        Consignment c = require(id);
        if (!c.getUserId().equals(userId)) {
            throw BusinessException.forbidden("只能操作自己的委托单");
        }
        return c;
    }

    private Consignment require(Long id) {
        Consignment c = id == null ? null : consignmentMapper.selectById(id);
        if (c == null) throw BusinessException.notFound("委托单不存在");
        return c;
    }

    private SysUser requireUser(Long userId) {
        SysUser user = userId == null ? null : userMapper.selectById(userId);
        if (user == null) throw BusinessException.unauthorized("登录状态已失效，请重新登录");
        if (!"PERSONAL".equals(user.getUserType())) {
            throw BusinessException.forbidden("个人委托仅面向个人账号，企业请使用自助发布");
        }
        return user;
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

    private String nextNo() {
        return "WT" + System.currentTimeMillis() + String.format("%03d", (int) (Math.random() * 1000));
    }

    private LocalDateTime parse(String text) {
        if (!notBlank(text)) return null;
        String v = text.trim();
        try {
            return v.length() <= 10
                    ? LocalDate.parse(v).atStartOfDay()
                    : LocalDateTime.parse(v, DATE_TIME);
        } catch (Exception e) {
            throw BusinessException.badRequest("时间格式不正确，应为 yyyy-MM-dd HH:mm:ss");
        }
    }

    private Long currentAccountId() {
        AdminPrincipal p = AuthContext.get();
        return p == null ? null : p.accountId();
    }

    private static boolean notBlank(String v) {
        return v != null && !v.isBlank();
    }
}
