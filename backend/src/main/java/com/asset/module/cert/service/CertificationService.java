package com.asset.module.cert.service;

import com.asset.common.crypto.CryptoService;
import com.asset.common.api.PageData;
import com.asset.common.exception.BusinessException;
import com.asset.module.auth.dto.AvailableVO;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.cert.dto.CertDtos;
import com.asset.module.cert.entity.IdentityVerify;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.admin.service.AuditActions;
import com.asset.module.admin.service.AuditTarget;
import com.asset.module.consign.entity.Consignment;
import com.asset.module.consign.mapper.ConsignmentMapper;
import com.asset.module.cert.entity.EnterpriseApply;
import com.asset.module.cert.mapper.EnterpriseApplyMapper;
import com.asset.module.cert.mapper.IdentityVerifyMapper;
import com.asset.module.message.entity.SysMessage;
import com.asset.module.message.mapper.SysMessageMapper;
import com.asset.module.portal.entity.Asset;
import com.asset.module.portal.entity.Listing;
import com.asset.module.portal.mapper.AssetMapper;
import com.asset.module.portal.mapper.ListingMapper;
import com.asset.security.AuthContext;
import com.asset.security.DataScopeService;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 认证中心（个人实名）。
 *
 * <p>这个模块的核心不是"存一张证件照"，而是三件容易做漏的事：
 * <ol>
 *   <li><b>身份证号不能明文落库</b>：AES-GCM 加密存 {@code id_card}，
 *       另存 SHA-256 哈希 {@code id_card_key} 做唯一键——同一明文每次密文都不同，
 *       拿密文做"一证一号"判断永远是错的；</li>
 *   <li><b>一证一号</b>：同一个人不能用两个账号各实一次，否则一个真实身份能刷多个账号；</li>
 *   <li><b>驳回要放行重提</b>：驳回时清掉 {@code id_card_key}，否则这个人被驳回一次后
 *       自己也不能再提交（键还被自己占着），活锁。</li>
 * </ol>
 */
@Service
public class CertificationService {

    private static final Logger log = LoggerFactory.getLogger(CertificationService.class);

    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_APPROVED = "APPROVED";
    private static final String STATUS_REJECTED = "REJECTED";

    private final SysUserMapper userMapper;
    private final IdentityVerifyMapper identityMapper;
    private final EnterpriseApplyMapper enterpriseMapper;
    private final ConsignmentMapper consignmentMapper;
    private final SysMessageMapper messageMapper;
    private final ListingMapper listingMapper;
    private final CryptoService crypto;
    private final AdminOperationLogger operationLogger;
    private final DataScopeService dataScope;
    private final AssetMapper assetMapper;

    public CertificationService(SysUserMapper userMapper,
                                IdentityVerifyMapper identityMapper,
                                EnterpriseApplyMapper enterpriseMapper,
                                ConsignmentMapper consignmentMapper,
                                SysMessageMapper messageMapper,
                                ListingMapper listingMapper,
                                CryptoService crypto,
                                AdminOperationLogger operationLogger,
                                DataScopeService dataScope,
                                AssetMapper assetMapper) {
        this.userMapper = userMapper;
        this.identityMapper = identityMapper;
        this.enterpriseMapper = enterpriseMapper;
        this.consignmentMapper = consignmentMapper;
        this.messageMapper = messageMapper;
        this.listingMapper = listingMapper;
        this.crypto = crypto;
        this.operationLogger = operationLogger;
        this.dataScope = dataScope;
        this.assetMapper = assetMapper;
    }

    // ------------------------------------------------------------------
    //  用户端
    // ------------------------------------------------------------------

    public CertDtos.MyCertificationVO myCertification(Long userId) {
        SysUser user = requireUser(userId);
        IdentityVerify identity = identityMapper.selectOne(
                Wrappers.<IdentityVerify>lambdaQuery().eq(IdentityVerify::getUserId, userId));

        String masked = identity != null ? identity.getIdCardMasked() : maskIdCard(null);
        // 企业驳回原因存在申请单上（sys_user 只存状态），页面要能直接告诉用户改什么
        EnterpriseApply apply = enterpriseMapper.selectOne(
                Wrappers.<EnterpriseApply>lambdaQuery().eq(EnterpriseApply::getUserId, userId));
        return new CertDtos.MyCertificationVO(
                user.getRole(),
                user.getUserType(),
                user.getIdentityStatus(),
                identity != null && STATUS_REJECTED.equals(identity.getStatus())
                        ? identity.getRejectReason() : null,
                identity != null ? identity.getRealName() : user.getRealName(),
                masked,
                // 材料地址以 user 表为准：提交时写在那里，重提会覆盖
                user.getIdCardFrontUrl(),
                user.getIdCardBackUrl(),
                user.getIdentitySubmittedAt(),
                user.getEnterpriseStatus(),
                apply != null && STATUS_REJECTED.equals(apply.getStatus()) ? apply.getRejectReason() : null,
                user.getCompany(),
                user.getCreditCode(),
                user.getContactTitle(),
                user.getInviteCode(),
                user.getLicenseUrl(),
                user.getAuthLetterUrl(),
                user.getEnterpriseSubmittedAt(),
                user.getPhone(),
                user.getCreatedAt());
    }

    /**
     * 提交个人实名。
     *
     * <p>与文档 B2 一致：加密存号码、哈希做唯一键、两张材料必须齐全、置 PENDING。
     */
    @Transactional
    public void submitIdentity(Long userId, CertDtos.IdentitySubmitRequest req) {
        SysUser user = requireUser(userId);

        if (STATUS_APPROVED.equals(user.getIdentityStatus())) {
            throw BusinessException.badRequest("你已完成实名认证，无需重复提交");
        }
        if (STATUS_PENDING.equals(user.getIdentityStatus())) {
            throw BusinessException.badRequest("实名认证正在审核中，请耐心等待");
        }

        String realName = req.realName().trim();
        String idCard = req.idCard().trim().toUpperCase();
        // 前端上传的图片会先压缩；超过 2MB 说明没压缩，
        // 直接进库会把行撑爆、把列表查询拖慢。正式环境这里只接受文件 URL。
        assertMaterialSize(req.idCardFrontUrl());
        assertMaterialSize(req.idCardBackUrl());
        assertIdCardChecksum(idCard);

        String key = crypto.hash(idCard);
        // 一证一号：被驳回的记录不占用（本人可重提）
        Long occupied = userMapper.selectCount(Wrappers.<SysUser>lambdaQuery()
                .eq(SysUser::getIdCardKey, key)
                .ne(SysUser::getId, userId)
                .ne(SysUser::getIdentityStatus, STATUS_REJECTED));
        if (occupied != null && occupied > 0) {
            throw BusinessException.badRequest("该身份证号已被其他账号实名，如有疑问请联系客服");
        }

        LocalDateTime now = LocalDateTime.now();
        String masked = maskIdCard(idCard);

        // 1) 用户主表：状态、密文、哈希、材料、提交时间
        // 注意：realName 不在提交时同步到账号资料——必须等审核通过（reviewIdentity）。
        // 否则"提交后驳回"也会留下一个未经核实的姓名，资料页就会显示假实名。
        LambdaUpdateWrapper<SysUser> update = Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, userId)
                .set(SysUser::getIdCard, crypto.encrypt(idCard))
                .set(SysUser::getIdCardKey, key)
                .set(SysUser::getIdentityStatus, STATUS_PENDING)
                .set(SysUser::getIdentitySubmittedAt, now)
                .set(SysUser::getIdCardFrontUrl, req.idCardFrontUrl())
                .set(SysUser::getIdCardBackUrl, req.idCardBackUrl());
        userMapper.update(null, update);

        // 2) 实名申请表：一个账号一条，重提覆盖（uk_user_id），不堆流水行
        IdentityVerify identity = identityMapper.selectOne(
                Wrappers.<IdentityVerify>lambdaQuery().eq(IdentityVerify::getUserId, userId));
        if (identity == null) {
            identity = new IdentityVerify();
            identity.setUserId(userId);
            identity.setRealName(realName);
            identity.setIdCard(crypto.encrypt(idCard));
            identity.setIdCardMasked(masked);
            identity.setStatus(STATUS_PENDING);
            identityMapper.insert(identity);
        } else {
            // 明确清空驳回原因与审核痕迹：上一次的结论不能跟着新提交一起显示
            identityMapper.update(null, Wrappers.<IdentityVerify>lambdaUpdate()
                    .eq(IdentityVerify::getId, identity.getId())
                    .set(IdentityVerify::getRealName, realName)
                    .set(IdentityVerify::getIdCard, crypto.encrypt(idCard))
                    .set(IdentityVerify::getIdCardMasked, masked)
                    .set(IdentityVerify::getStatus, STATUS_PENDING)
                    .set(IdentityVerify::getRejectReason, null)
                    .set(IdentityVerify::getReviewerId, null)
                    .set(IdentityVerify::getReviewedAt, null));
        }
        log.info("账号 {} 提交实名认证（{}）", user.getUsername(), masked);
    }

    /** 身份证号是否可被当前账号使用（表单失焦预检） */
    public AvailableVO checkIdCard(String idCard, Long currentUserId) {
        String normalized = idCard == null ? "" : idCard.trim().toUpperCase();
        if (!normalized.matches("^\\d{17}[\\dX]$")) {
            return AvailableVO.of(false, "身份证号格式不正确");
        }
        if (!validChecksum(normalized)) {
            return AvailableVO.of(false, "身份证号校验位不正确，请核对后重试");
        }
        Long occupied = userMapper.selectCount(Wrappers.<SysUser>lambdaQuery()
                .eq(SysUser::getIdCardKey, crypto.hash(normalized))
                .ne(currentUserId != null, SysUser::getId, currentUserId)
                .ne(SysUser::getIdentityStatus, STATUS_REJECTED));
        return occupied != null && occupied > 0
                ? AvailableVO.of(false, "该身份证号已被其他账号实名，如有疑问请联系客服")
                : AvailableVO.of(true, "ok");
    }

    /** 提交企业资质（B3）：营业执照 + 授权委托书必传，一码一企 */
    @Transactional
    public void submitEnterprise(Long userId, CertDtos.EnterpriseSubmitRequest req) {
        SysUser user = requireUser(userId);
        if (!"ENTERPRISE".equals(user.getUserType()) && !"ENTERPRISE".equals(user.getRole())) {
            throw BusinessException.badRequest("当前账号不是企业账号，无需提交企业资质");
        }
        if (STATUS_APPROVED.equals(user.getEnterpriseStatus())) {
            throw BusinessException.badRequest("企业资质已认证通过，无需重复提交");
        }
        if (STATUS_PENDING.equals(user.getEnterpriseStatus())) {
            throw BusinessException.badRequest("企业资质正在审核中，请耐心等待");
        }

        String company = req.company().trim();
        String creditCode = req.creditCode().trim().toUpperCase();
        if (creditCode.length() != 18) {
            throw BusinessException.badRequest("统一社会信用代码为 18 位");
        }
        // 一码一企：同一个信用代码不能被两个账号认证（被驳回的不占用）
        Long occupied = enterpriseMapper.selectCount(Wrappers.<EnterpriseApply>lambdaQuery()
                .eq(EnterpriseApply::getCreditCode, creditCode)
                .ne(EnterpriseApply::getUserId, userId)
                .ne(EnterpriseApply::getStatus, STATUS_REJECTED));
        if (occupied != null && occupied > 0) {
            throw BusinessException.badRequest("该统一社会信用代码已被其他账号认证，如有疑问请联系客服");
        }

        LocalDateTime now = LocalDateTime.now();
        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, userId)
                .set(SysUser::getCompany, company)
                .set(SysUser::getCreditCode, creditCode)
                .set(SysUser::getContactTitle, blankToNull(req.contactTitle()))
                .set(SysUser::getLicenseUrl, req.licenseUrl())
                .set(SysUser::getAuthLetterUrl, req.authLetterUrl())
                .set(SysUser::getEnterpriseStatus, STATUS_PENDING)
                .set(SysUser::getEnterpriseSubmittedAt, now));

        EnterpriseApply apply = enterpriseMapper.selectOne(
                Wrappers.<EnterpriseApply>lambdaQuery().eq(EnterpriseApply::getUserId, userId));
        if (apply == null) {
            apply = new EnterpriseApply();
            apply.setUserId(userId);
            apply.setCompany(company);
            apply.setCreditCode(creditCode);
            apply.setContactName(user.getRealName() == null ? user.getNickname() : user.getRealName());
            apply.setContactTitle(blankToNull(req.contactTitle()));
            apply.setContactPhone(user.getPhone() == null ? "" : user.getPhone());
            apply.setInviteCode(user.getInviteCode());
            apply.setLicenseUrl(req.licenseUrl());
            apply.setAuthLetterUrl(req.authLetterUrl());
            apply.setStatus(STATUS_PENDING);
            enterpriseMapper.insert(apply);
        } else {
            enterpriseMapper.update(null, Wrappers.<EnterpriseApply>lambdaUpdate()
                    .eq(EnterpriseApply::getId, apply.getId())
                    .set(EnterpriseApply::getCompany, company)
                    .set(EnterpriseApply::getCreditCode, creditCode)
                    .set(EnterpriseApply::getContactTitle, blankToNull(req.contactTitle()))
                    .set(EnterpriseApply::getLicenseUrl, req.licenseUrl())
                    .set(EnterpriseApply::getAuthLetterUrl, req.authLetterUrl())
                    .set(EnterpriseApply::getStatus, STATUS_PENDING)
                    .set(EnterpriseApply::getRejectReason, null)
                    .set(EnterpriseApply::getReviewerId, null)
                    .set(EnterpriseApply::getReviewedAt, null));
        }
        log.info("账号 {} 提交企业资质（{}）", user.getUsername(), creditCode);
    }

    /** 审核企业资质（B5）：通过后才能发布资产 */
    @Transactional
    public void reviewEnterprise(Long userId, boolean approved, String rejectReason, String remark) {
        SysUser user = requireUser(userId);
        EnterpriseApply apply = enterpriseMapper.selectOne(
                Wrappers.<EnterpriseApply>lambdaQuery().eq(EnterpriseApply::getUserId, userId));
        if (apply == null) {
            throw BusinessException.badRequest("该账号尚未提交企业资质材料");
        }
        if (!STATUS_PENDING.equals(apply.getStatus())) {
            throw BusinessException.badRequest("该企业资质申请已处理过，请勿重复审核");
        }
        if (!approved && (rejectReason == null || rejectReason.isBlank())) {
            throw BusinessException.badRequest("驳回必须说明原因，企业需要知道该怎么改");
        }

        LocalDateTime now = LocalDateTime.now();
        enterpriseMapper.update(null, Wrappers.<EnterpriseApply>lambdaUpdate()
                .eq(EnterpriseApply::getId, apply.getId())
                .set(EnterpriseApply::getStatus, approved ? STATUS_APPROVED : STATUS_REJECTED)
                .set(EnterpriseApply::getRejectReason, approved ? null : rejectReason.trim())
                .set(EnterpriseApply::getReviewerId,
                        AuthContext.get() == null ? null : AuthContext.get().accountId())
                .set(EnterpriseApply::getReviewedAt, now));

        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, userId)
                .set(SysUser::getEnterpriseStatus, approved ? STATUS_APPROVED : STATUS_REJECTED));

        pushMessage(userId, approved ? "企业资质已通过" : "企业资质未通过",
                approved
                        ? "你的企业资质已通过审核，现在可以发布资产（发布后仍需平台审核才会上架）。"
                        : "驳回原因：" + rejectReason.trim() + "。请修改材料后重新提交。",
                "/my/certification");
        operationLogger.log(AuthContext.get(), "审核中心", "REVIEW_ENTERPRISE", "企业",
                "企业 " + (user.getCompany() == null ? user.getUsername() : user.getCompany()),
                (approved ? "通过" : "驳回") + "企业资质审核（" + user.getUsername() + "）",
                (rejectReason == null || rejectReason.isBlank() ? "" : "原因：" + rejectReason.trim())
                        + (remark == null || remark.isBlank() ? "" : "；备注：" + remark.trim()),
                "待审核", approved ? "已通过（可发布资产）" : "已驳回");
        log.info("账号 {} 企业资质审核{}（{}）", user.getUsername(), approved ? "通过" : "驳回", remark);
    }

    // ------------------------------------------------------------------
    //  后台
    // ------------------------------------------------------------------

    public CertDtos.AdminUserDetailVO adminDetail(Long userId) {
        SysUser user = requireUser(userId);
        IdentityVerify identity = identityMapper.selectOne(
                Wrappers.<IdentityVerify>lambdaQuery().eq(IdentityVerify::getUserId, userId));
        EnterpriseApply apply = enterpriseMapper.selectOne(
                Wrappers.<EnterpriseApply>lambdaQuery().eq(EnterpriseApply::getUserId, userId));
        // 材料查看留痕：这个接口是审核抽屉取证件照/营业执照的唯一入口
        operationLogger.logMaterialView(AuthContext.get(), "账号",
                "账号 @" + (user.getUsername() == null ? String.valueOf(userId) : user.getUsername()),
                materialKinds(user));
        return new CertDtos.AdminUserDetailVO(
                user.getId(), user.getUsername(), user.getNickname(), user.getRealName(),
                user.getPhone(), user.getRole(), user.getUserType(), statusOf(user),
                user.getIdentityStatus(),
                identity != null && STATUS_REJECTED.equals(identity.getStatus())
                        ? identity.getRejectReason() : null,
                identity != null ? identity.getIdCardMasked() : null,
                user.getIdCardFrontUrl(), user.getIdCardBackUrl(),
                user.getIdentitySubmittedAt(),
                user.getEnterpriseStatus(),
                user.getCompany(), user.getCreditCode(), user.getContactTitle(), user.getInviteCode(),
                user.getLicenseUrl(), user.getAuthLetterUrl(),
                user.getEnterpriseSubmittedAt(),
                apply != null && STATUS_REJECTED.equals(apply.getStatus())
                        ? apply.getRejectReason() : null,
                user.getCreatedAt());
    }

    /** 该账号当前有几类材料可看；全空时返回 null（不写空审计） */
    private String materialKinds(SysUser user) {
        java.util.List<String> kinds = new java.util.ArrayList<>();
        if (notBlank(user.getIdCardFrontUrl())) kinds.add("身份证正面");
        if (notBlank(user.getIdCardBackUrl())) kinds.add("身份证反面");
        if (notBlank(user.getLicenseUrl())) kinds.add("营业执照");
        if (notBlank(user.getAuthLetterUrl())) kinds.add("授权委托书");
        return kinds.isEmpty() ? null : String.join(",", kinds);
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * 查看完整敏感信息（手机号 / 身份证号）。
     *
     * <p>身份证号在库里是 AES-GCM 密文，全系统只有这里解密；每次调用都写一条
     * REVEAL 审计——审核员需要核对号码，但"能看见"本身必须留痕。
     * 列表接口永远不下发完整值（见 {@link CertDtos.AdminUserDetailVO} 的注释）。
     */
    public String revealSensitive(Long userId, String field) {
        SysUser user = requireUser(userId);
        String f = field == null ? "" : field.trim();
        String value;
        String label;
        if ("phone".equals(f)) {
            value = user.getPhone();
            label = "查看完整手机号";
        } else if ("idCard".equals(f)) {
            if (user.getIdCard() == null || user.getIdCard().isBlank()) {
                throw BusinessException.badRequest("该账号尚未提交身份证号");
            }
            value = crypto.decrypt(user.getIdCard());
            label = "查看完整身份证号";
        } else {
            throw BusinessException.badRequest("不支持的字段类型");
        }
        operationLogger.entry(AuthContext.get(), "认证审核", AuditActions.REVEAL)
                .target(AuditTarget.ACCOUNT, "账号 @" + user.getUsername() + " · " + (("phone".equals(f)) ? "手机号" : "身份证号"))
                .detail(label + "（审核核对需要，明文不写日志）")
                .diff("列表脱敏展示", "当次明文可见")
                .write();
        return value == null ? "" : value;
    }

    /** 审核结论：通过 → APPROVED 并保留哈希；驳回 → REJECTED 且清空哈希（允许本人重提） */    @Transactional
    public void reviewIdentity(Long userId, boolean approved, String rejectReason, String remark) {
        SysUser user = requireUser(userId);
        IdentityVerify identity = identityMapper.selectOne(
                Wrappers.<IdentityVerify>lambdaQuery().eq(IdentityVerify::getUserId, userId));
        if (identity == null) {
            throw BusinessException.badRequest("该用户尚未提交实名认证材料");
        }
        if (!STATUS_PENDING.equals(identity.getStatus())) {
            throw BusinessException.badRequest("该实名申请已处理过，请勿重复审核");
        }
        if (!approved && (rejectReason == null || rejectReason.isBlank())) {
            throw BusinessException.badRequest("驳回必须说明原因，用户需要知道该怎么改");
        }

        LocalDateTime now = LocalDateTime.now();
        identityMapper.update(null, Wrappers.<IdentityVerify>lambdaUpdate()
                .eq(IdentityVerify::getId, identity.getId())
                .set(IdentityVerify::getStatus, approved ? STATUS_APPROVED : STATUS_REJECTED)
                .set(IdentityVerify::getRejectReason, approved ? null : rejectReason.trim())
                .set(IdentityVerify::getReviewedAt, now));

        LambdaUpdateWrapper<SysUser> userUpdate = Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, userId)
                .set(SysUser::getIdentityStatus, approved ? STATUS_APPROVED : STATUS_REJECTED);
        if (approved) {
            // 实名通过 → 把核实的姓名同步到账号资料（资料页的"真实姓名"只读展示这个值）
            userUpdate.set(SysUser::getRealName, identity.getRealName());
        } else {
            // 关键：驳回必须释放身份证哈希，否则本人也重提不了（活锁）
            userUpdate.set(SysUser::getIdCardKey, null);
            // 驳回不留未经核实的姓名
            userUpdate.set(SysUser::getRealName, null);
        }
        userMapper.update(null, userUpdate);

        pushMessage(userId, approved
                ? "实名认证已通过"
                : "实名认证未通过",
                approved
                        ? "你的实名认证已通过，现在可以正常提交意向、报名参拍。"
                        : "驳回原因：" + rejectReason.trim() + "。请修改后重新提交。",
                "/my/certification");

        operationLogger.log(AuthContext.get(), "审核中心", "REVIEW_IDENTITY", "账号",
                "账号 @" + user.getUsername(),
                (approved ? "通过" : "驳回") + "实名认证审核（"
                        + (user.getNickname() == null ? user.getUsername() : user.getNickname()) + "）",
                (rejectReason == null || rejectReason.isBlank() ? "" : "原因：" + rejectReason.trim())
                        + (remark == null || remark.isBlank() ? "" : "；备注：" + remark.trim()),
                "待审核", approved ? "已通过" : "已驳回");
        log.info("账号 {} 实名认证审核{}（{}）", user.getUsername(), approved ? "通过" : "驳回", remark);
    }

    /**
     * 审核中心待审队列（四类都取真实数据，且按 `scopeRegions` 收敛）。
     *
     * <p>三条口径：
     * <ol>
     *   <li><b>队列与角标共用同一份数据源</b>（pendingXxx 方法），从根上杜绝「角标有数、
     *       点进去空白」；</li>
     *   <li><b>SYSTEM / SUPER / 未配置 scope_regions = 不限</b>，与其他模块完全一致；</li>
     *   <li><b>信息不足时放行</b>：名下没有资产的新企业 / 新用户、以及还没生成资产的委托
     *       （region_path 与 asset.region 口径不同），不能因为「没有区域」就被隐藏——
     *       漏审一个待办比多显示一条严重得多。</li>
     * </ol>
     *
     * <p>注意 {@code id}：实名 / 企业是**账号 ID**（审核对象是这个人），
     * 资产 / 委托是**业务对象 ID**，前端只对前两类打开审核抽屉。
     */
    public List<CertDtos.ReviewQueueRow> reviewQueue(String type) {
        DataScopeService.RegionScope scope = scope();
        if (type == null || type.isBlank() || "identity".equals(type)) {
            return identityQueue(pendingIdentities(scope));
        }
        return switch (type) {
            case "enterprise" -> enterpriseQueue(pendingEnterpriseUsers(scope));
            case "asset" -> assetQueue(pendingListings(scope));
            case "consignment" -> consignmentQueue(pendingConsignments());
            default -> List.of();
        };
    }

    /** 四类待审计数：直接复用队列的数据源，口径天然一致 */
    public CertDtos.ReviewCountsVO reviewCounts() {
        DataScopeService.RegionScope scope = scope();
        return new CertDtos.ReviewCountsVO(
                pendingIdentities(scope).size(),
                pendingEnterpriseUsers(scope).size(),
                pendingListings(scope).size(),
                pendingConsignments().size());
    }

    // ------------------------------------------------------------------
    //  待审数据源（唯一事实源：队列与计数都从这里取）
    // ------------------------------------------------------------------

    private DataScopeService.RegionScope scope() {
        return dataScope.current();
    }

    private List<IdentityVerify> pendingIdentities(DataScopeService.RegionScope scope) {
        List<IdentityVerify> rows = identityMapper.selectList(
                Wrappers.<IdentityVerify>lambdaQuery()
                        .eq(IdentityVerify::getStatus, STATUS_PENDING)
                        .orderByAsc(IdentityVerify::getCreatedAt));
        if (!scope.restricted()) return rows;
        return rows.stream().filter(r -> accountInScope(r.getUserId(), scope)).toList();
    }

    private List<SysUser> pendingEnterpriseUsers(DataScopeService.RegionScope scope) {
        List<SysUser> rows = userMapper.selectList(
                Wrappers.<SysUser>lambdaQuery()
                        .eq(SysUser::getEnterpriseStatus, STATUS_PENDING)
                        .orderByAsc(SysUser::getEnterpriseSubmittedAt));
        if (!scope.restricted()) return rows;
        return rows.stream().filter(u -> accountInScope(u.getId(), scope)).toList();
    }

    private List<Listing> pendingListings(DataScopeService.RegionScope scope) {
        List<Listing> rows = listingMapper.selectList(
                Wrappers.<Listing>lambdaQuery()
                        .eq(Listing::getReviewStatus, STATUS_PENDING)
                        .orderByAsc(Listing::getSubmittedReviewAt, Listing::getCreatedAt));
        if (!scope.restricted()) return rows;
        Map<Long, String> regions = regionsOf(rows.stream().map(Listing::getAssetId).toList());
        return rows.stream()
                .filter(r -> scope.contains(regions.get(r.getAssetId())))
                .toList();
    }

    /** 委托发生在建资产之前，region_path 与 asset.region 口径不同，暂不按区域收敛（见类注释第 3 条） */
    private List<Consignment> pendingConsignments() {
        return consignmentMapper.selectList(
                Wrappers.<Consignment>lambdaQuery()
                        .in(Consignment::getStatus, List.of("APPLIED", "SUBMITTED", "REVIEWING"))
                        .eq(Consignment::getDeleted, 0)
                        .orderByAsc(Consignment::getConsignStart));
    }

    /**
     * 账号是否在审核员的数据范围内：看该账号名下资产的区域。
     * 名下无资产（新注册 / 还没发布）时**放行**，否则新企业永远进不了待审队列。
     */
    private boolean accountInScope(Long userId, DataScopeService.RegionScope scope) {
        List<Long> assetIds = listingMapper.selectList(Wrappers.<Listing>lambdaQuery()
                        .select(Listing::getAssetId)
                        .eq(Listing::getOwnerAccountId, userId))
                .stream().map(Listing::getAssetId).toList();
        if (assetIds.isEmpty()) return true;
        return regionsOf(assetIds).values().stream().anyMatch(scope::contains);
    }

    private Map<Long, String> regionsOf(List<Long> assetIds) {
        Map<Long, String> result = new HashMap<>();
        List<Long> ids = assetIds.stream().filter(Objects::nonNull).distinct().toList();
        if (!ids.isEmpty()) {
            for (Asset a : assetMapper.selectBatchIds(ids)) {
                result.put(a.getId(), a.getRegion());
            }
        }
        return result;
    }

    // ------------------------------------------------------------------
    //  队列行组装
    // ------------------------------------------------------------------

    private List<CertDtos.ReviewQueueRow> identityQueue(List<IdentityVerify> pendings) {
        List<CertDtos.ReviewQueueRow> rows = new ArrayList<>(pendings.size());
        for (IdentityVerify identity : pendings) {
            SysUser user = userMapper.selectById(identity.getUserId());
            if (user == null) continue;
            rows.add(new CertDtos.ReviewQueueRow(
                    identity.getUserId(),
                    "identity",
                    identity.getRealName(),
                    maskPhone(user.getPhone()) + " · " + user.getUsername(),
                    identity.getCreatedAt(),
                    hoursSince(identity.getCreatedAt()),
                    STATUS_PENDING.equals(user.getEnterpriseStatus()) ? "企业资质同时在审" : null));
        }
        return rows;
    }

    /** 企业队列以 sys_user 为准（与角标同源），再按 userId 补申请单信息 */
    private List<CertDtos.ReviewQueueRow> enterpriseQueue(List<SysUser> pendings) {
        List<CertDtos.ReviewQueueRow> rows = new ArrayList<>(pendings.size());
        for (SysUser user : pendings) {
            EnterpriseApply apply = enterpriseMapper.selectOne(
                    Wrappers.<EnterpriseApply>lambdaQuery().eq(EnterpriseApply::getUserId, user.getId()));
            String company = apply != null && apply.getCompany() != null
                    ? apply.getCompany() : user.getCompany();
            String credit = apply != null && apply.getCreditCode() != null
                    ? apply.getCreditCode() : user.getCreditCode();
            String phone = apply != null && apply.getContactPhone() != null
                    ? apply.getContactPhone() : user.getPhone();
            LocalDateTime submittedAt = user.getEnterpriseSubmittedAt() != null
                    ? user.getEnterpriseSubmittedAt()
                    : (apply != null ? apply.getCreatedAt() : user.getCreatedAt());
            String extra = null;
            if (apply == null) {
                extra = "申请单缺失，请核对材料";
            } else if (STATUS_PENDING.equals(user.getIdentityStatus())) {
                extra = "经办人实名同时在审";
            }
            rows.add(new CertDtos.ReviewQueueRow(
                    user.getId(),
                    "enterprise",
                    company == null ? user.getUsername() : company,
                    creditCodeMasked(credit) + " · " + maskPhone(phone),
                    submittedAt,
                    hoursSince(submittedAt),
                    extra));
        }
        return rows;
    }

    private List<CertDtos.ReviewQueueRow> assetQueue(List<Listing> pendings) {
        List<CertDtos.ReviewQueueRow> rows = new ArrayList<>(pendings.size());
        for (Listing listing : pendings) {
            LocalDateTime submittedAt = listing.getSubmittedReviewAt() != null
                    ? listing.getSubmittedReviewAt() : listing.getCreatedAt();
            String source = switch (listing.getPublishSource() == null ? "" : listing.getPublishSource()) {
                case "CONSIGNMENT" -> "个人委托";
                case "ENTERPRISE" -> "企业自主发布";
                default -> "平台发布";
            };
            rows.add(new CertDtos.ReviewQueueRow(
                    listing.getId(),
                    "asset",
                    listing.getTitle(),
                    source + " · " + (listing.getPublishType() == null ? "" : listing.getPublishType()),
                    submittedAt,
                    hoursSince(submittedAt),
                    ownerName(listing.getOwnerAccountId())));
        }
        return rows;
    }

    private List<CertDtos.ReviewQueueRow> consignmentQueue(List<Consignment> pendings) {
        List<CertDtos.ReviewQueueRow> rows = new ArrayList<>(pendings.size());
        for (Consignment c : pendings) {
            LocalDateTime submittedAt = c.getSubmittedAt() != null
                    ? c.getSubmittedAt()
                    : (c.getConsignStart() != null ? c.getConsignStart() : c.getCreatedAt());
            String stage = switch (c.getStatus()) {
                case "APPLIED" -> "待受理";
                case "SUBMITTED" -> "待核验";
                case "REVIEWING" -> "核验中";
                default -> c.getStatus();
            };
            rows.add(new CertDtos.ReviewQueueRow(
                    c.getId(),
                    "consignment",
                    c.getTitle(),
                    c.getConsignNo() + " · " + c.getOwnerName(),
                    submittedAt,
                    hoursSince(submittedAt),
                    stage));
        }
        return rows;
    }

    private String ownerName(Long accountId) {
        if (accountId == null) return null;
        SysUser owner = userMapper.selectById(accountId);
        return owner == null ? null : "主体 @" + owner.getUsername();
    }

    /** 信用代码脱敏：保留前 4 后 4 */
    private static String creditCodeMasked(String code) {
        if (code == null || code.length() < 10) return "***";
        return code.substring(0, 4) + "**********" + code.substring(code.length() - 4);
    }

    /**
     * 企业资质申请记录（含已通过 / 已驳回的历史）。
     *
     * <p>与"待审队列"的区别：队列只给待办，这里给运营查「这家企业什么时候提交过、
     * 谁审的、为什么驳回」。列表一律脱敏，且**不下发材料地址**——材料只能由
     * 审核详情接口按需下发，避免列表响应把证件照 URL 撒给所有能看列表的人。
     */
    public PageData<CertDtos.EnterpriseApplicationVO> enterpriseApplications(int page, int size) {
        int p = Math.max(1, page);
        int limit = Math.min(100, Math.max(1, size));
        DataScopeService.RegionScope scope = scope();
        List<SysUser> users = userMapper.selectList(
                Wrappers.<SysUser>lambdaQuery()
                        .eq(SysUser::getUserType, "ENTERPRISE")
                        .or(w -> w.eq(SysUser::getRole, "ENTERPRISE"))
                        .orderByDesc(SysUser::getEnterpriseSubmittedAt));
        if (scope.restricted()) {
            users = users.stream().filter(u -> accountInScope(u.getId(), scope)).toList();
        }
        long total = users.size();
        int from = Math.min((p - 1) * limit, users.size());
        int to = Math.min(from + limit, users.size());
        List<CertDtos.EnterpriseApplicationVO> rows = users.subList(from, to).stream()
                .map(this::toApplicationVO)
                .toList();
        return PageData.of(rows, total, p, limit);
    }

    private CertDtos.EnterpriseApplicationVO toApplicationVO(SysUser user) {
        EnterpriseApply apply = enterpriseMapper.selectOne(
                Wrappers.<EnterpriseApply>lambdaQuery().eq(EnterpriseApply::getUserId, user.getId()));
        String status = user.getEnterpriseStatus() == null ? "NONE" : user.getEnterpriseStatus();
        Long published = listingMapper.selectCount(Wrappers.<Listing>lambdaQuery()
                .eq(Listing::getOwnerAccountId, user.getId()));
        boolean materialsComplete = apply != null
                && apply.getLicenseUrl() != null && !apply.getLicenseUrl().isBlank()
                && apply.getAuthLetterUrl() != null && !apply.getAuthLetterUrl().isBlank();
        return new CertDtos.EnterpriseApplicationVO(
                user.getId(),
                user.getUsername(),
                apply != null && apply.getCompany() != null ? apply.getCompany() : user.getCompany(),
                creditCodeMasked(apply != null ? apply.getCreditCode() : user.getCreditCode()),
                apply != null ? apply.getContactName() : user.getRealName(),
                maskPhone(apply != null ? apply.getContactPhone() : user.getPhone()),
                apply != null ? apply.getContactTitle() : user.getContactTitle(),
                status,
                user.getEnterpriseSubmittedAt() != null
                        ? user.getEnterpriseSubmittedAt()
                        : (apply != null ? apply.getCreatedAt() : null),
                apply != null ? apply.getReviewedAt() : null,
                apply != null && STATUS_REJECTED.equals(apply.getStatus())
                        ? apply.getRejectReason() : null,
                published == null ? 0L : published,
                materialsComplete,
                user.getIdentityStatus());
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    private SysUser requireUser(Long userId) {
        SysUser user = userId == null ? null : userMapper.selectById(userId);
        if (user == null) throw BusinessException.notFound("账号不存在");
        return user;
    }

    private void pushMessage(Long userId, String title, String content, String link) {
        SysMessage message = new SysMessage();
        message.setUserId(userId);
        message.setMsgType(SysMessage.TYPE_SYSTEM);
        message.setTitle(title);
        message.setContent(content);
        message.setLink(link);
        message.setIsRead(0);
        messageMapper.insert(message);
    }

    private static String statusOf(SysUser user) {
        if (user.getDeleted() != null && user.getDeleted() == 1) return "DELETED";
        if (user.getStatus() != null && user.getStatus() == 0) return "DISABLED";
        return "NORMAL";
    }

    /** 330106********1234：保留前 6 后 4，中间固定 8 个星号 */
    public static String maskIdCard(String idCard) {
        if (idCard == null || idCard.length() < 10) return "";
        return idCard.substring(0, 6) + "********" + idCard.substring(idCard.length() - 4);
    }

    private static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) return "***";
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    /** 空串统一转 null：库里有 '' 会让"是否填写"的判断全错 */
    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static long hoursSince(LocalDateTime time) {
        if (time == null) return 0;
        return Math.max(0, Duration.between(time, LocalDateTime.now()).toHours());
    }

    private void assertMaterialSize(String url) {
        if (url != null && url.length() > 2_000_000) {
            throw BusinessException.badRequest("证件照片过大，请压缩后重新上传（单张不超过 2MB）");
        }
    }

    private void assertIdCardChecksum(String idCard) {
        if (!validChecksum(idCard)) {
            throw BusinessException.badRequest("身份证号校验位不正确，请核对后重试");
        }
    }

    /**
     * GB 11643 校验位（最后一位）。不校验的话，随手编的 18 位数字也能通过，
     * 审核时才发现是假号，等于把脏活推给人工。
     */
    private static boolean validChecksum(String idCard) {
        if (idCard == null || !idCard.matches("^\\d{17}[\\dX]$")) return false;
        int[] weights = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};
        char[] codes = {'1', '0', 'X', '9', '8', '7', '6', '5', '4', '3', '2'};
        int sum = 0;
        for (int i = 0; i < 17; i++) {
            sum += (idCard.charAt(i) - '0') * weights[i];
        }
        return codes[sum % 11] == idCard.charAt(17);
    }
}
