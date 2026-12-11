package com.asset.module.admin.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.admin.dto.AdminUserVO;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.auth.service.LoginLogService;
import com.asset.module.cert.entity.IdentityVerify;
import com.asset.module.cert.mapper.IdentityVerifyMapper;
import com.asset.module.cert.service.CertificationService;
import com.asset.module.lead.dto.LeadVO;
import com.asset.module.lead.service.LeadService;
import com.asset.module.message.entity.SysMessage;
import com.asset.module.message.mapper.SysMessageMapper;
import com.asset.module.portal.entity.Listing;
import com.asset.module.portal.mapper.ListingMapper;
import com.asset.module.portal.service.AdminListingService;
import com.asset.module.admin.service.AuditActions;
import com.asset.module.admin.service.AuditTarget;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 账号治理（用户管理 / 企业管理共用一套服务）。
 *
 * <p>两个页面字段与筛选项不同，但底层是同一批动作：封禁、解封、注销复核、删除、恢复、发消息。
 * 分成两个 Service 会立刻出现"用户在左页能封、企业只能右页封"的重复实现，规则也会漂移。
 *
 * <p>三条边界：
 * <ol>
 *   <li><b>不碰管理员账号</b>：管理员在「系统管理 → 管理员」里治理，这里见到 role=ADMIN 一律拒绝；</li>
 *   <li><b>封禁企业连带下架其资产</b>：账号都封了资产还挂着在卖，是对买家的误导；</li>
 *   <li><b>注销是逻辑删除</b>：`deleted=1` + 原因 + 时间，绝不物理删除——线索、成交、审计都要能回溯。</li>
 * </ol>
 */
@Service
public class AdminUserService {

    private static final Logger log = LoggerFactory.getLogger(AdminUserService.class);

    private static final String ROLE_ADMIN = "ADMIN";
    private static final String TYPE_ENTERPRISE = "ENTERPRISE";
    /** 注销冷静期：申请后 7 天内本人可撤回 */
    private static final int CANCEL_COOLING_DAYS = 7;

    private final SysUserMapper userMapper;
    private final ListingMapper listingMapper;
    private final SysMessageMapper messageMapper;
    private final IdentityVerifyMapper identityMapper;
    private final LeadService leadService;
    private final AdminListingService listingService;
    private final JdbcTemplate jdbc;
    private final LoginLogService loginLogService;
    private final AdminOperationLogger operationLogger;
    private final DeniedAuditLogger deniedAudit;

    public AdminUserService(SysUserMapper userMapper,
                            ListingMapper listingMapper,
                            SysMessageMapper messageMapper,
                            IdentityVerifyMapper identityMapper,
                            LeadService leadService,
                            AdminListingService listingService,
                            JdbcTemplate jdbc,
                            LoginLogService loginLogService,
                            AdminOperationLogger operationLogger,
                            DeniedAuditLogger deniedAudit) {
        this.userMapper = userMapper;
        this.listingMapper = listingMapper;
        this.messageMapper = messageMapper;
        this.identityMapper = identityMapper;
        this.leadService = leadService;
        this.listingService = listingService;
        this.jdbc = jdbc;
        this.loginLogService = loginLogService;
        this.operationLogger = operationLogger;
        this.deniedAudit = deniedAudit;
    }

    // ------------------------------------------------------------------
    //  列表
    // ------------------------------------------------------------------

    /**
     * 账号列表。
     *
     * @param type          PERSONAL / ENTERPRISE，为空则两类都出（只供审计用）
     * @param keyword       账号 / 昵称 / 真实姓名 / 手机号 / 单位名称
     * @param status        NORMAL / DISABLED / DELETED
     * @param verifyStatus  个人看实名状态，企业看资质状态
     * @param cancelPending 只看待处理注销申请
     * @param unbanPending  只看待复核解封申请
     */
    public List<AdminUserVO> list(String type, String keyword, String status, String verifyStatus,
                                  boolean cancelPending, boolean unbanPending) {
        LambdaQueryWrapper<SysUser> wrapper = Wrappers.<SysUser>lambdaQuery()
                .ne(SysUser::getRole, ROLE_ADMIN);
        if (notBlank(type)) {
            wrapper.eq(SysUser::getUserType, type);
        } else {
            wrapper.isNotNull(SysUser::getUserType);
        }
        if (notBlank(keyword)) {
            String kw = keyword.trim();
            wrapper.and(x -> x.like(SysUser::getUsername, kw)
                    .or().like(SysUser::getNickname, kw)
                    .or().like(SysUser::getRealName, kw)
                    .or().like(SysUser::getPhone, kw)
                    .or().like(SysUser::getCompany, kw));
        }
        if ("DELETED".equals(status)) {
            // @TableLogic 会把 deleted = 1 全部过滤掉，已注销列表只能走裸 SQL
            return toVOList(listDeleted(type, keyword, verifyStatus));
        }
        if (cancelPending) {
            wrapper.eq(SysUser::getCancelStatus, "PENDING");
        }
        if (unbanPending) {
            wrapper.eq(SysUser::getUnbanStatus, "PENDING");
        }
        if (notBlank(status)) {
            switch (status) {
                case "DISABLED" -> wrapper.eq(SysUser::getStatus, 0);
                case "NORMAL" -> wrapper.eq(SysUser::getStatus, 1);
                default -> { }
            }
        } else {
            // 默认不列已注销：绝大多数运营动作发生在在用账号上
            wrapper.eq(SysUser::getDeleted, 0);
        }
        if (notBlank(verifyStatus)) {
            if (TYPE_ENTERPRISE.equals(type)) {
                wrapper.eq(SysUser::getEnterpriseStatus, verifyStatus);
            } else {
                wrapper.eq(SysUser::getIdentityStatus, verifyStatus);
            }
        }
        wrapper.orderByDesc(SysUser::getCreatedAt).orderByDesc(SysUser::getId);

        List<SysUser> rows = userMapper.selectList(wrapper);
        return toVOList(rows);
    }

    /** 已注销账号（@TableLogic 挡住了普通查询，这里直接查库） */
    private List<SysUser> listDeleted(String type, String keyword, String verifyStatus) {
        StringBuilder sql = new StringBuilder(
                "SELECT * FROM sys_user WHERE deleted = 1 AND role <> 'ADMIN'");
        List<Object> args = new ArrayList<>();
        if (notBlank(type)) {
            sql.append(" AND user_type = ?");
            args.add(type);
        }
        if (notBlank(keyword)) {
            sql.append(" AND (username LIKE ? OR nickname LIKE ? OR real_name LIKE ?"
                    + " OR phone LIKE ? OR company LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            for (int i = 0; i < 5; i++) args.add(like);
        }
        if (notBlank(verifyStatus)) {
            sql.append("ENTERPRISE".equals(type)
                    ? " AND enterprise_status = ?" : " AND identity_status = ?");
            args.add(verifyStatus);
        }
        sql.append(" ORDER BY deleted_at DESC, id DESC");
        return jdbc.query(sql.toString(), new org.springframework.jdbc.core.BeanPropertyRowMapper<>(SysUser.class),
                args.toArray());
    }

    private List<AdminUserVO> toVOList(List<SysUser> rows) {
        return toVOList(rows, Map.of());
    }

    /**
     * @param idCardMasked 账号 → 脱敏身份证；只有详情页会传，列表传空
     *                     （列表一页 20 行解密 20 次没有意义，且整页截图的风险更高）
     */
    private List<AdminUserVO> toVOList(List<SysUser> rows, Map<Long, String> idCardMasked) {
        return toVOList(rows, idCardMasked, Map.of(), Map.of());
    }

    /** 详情用：额外带上证件照（列表永不下发，避免整页截图外流） */
    private List<AdminUserVO> toVOList(List<SysUser> rows, Map<Long, String> idCardMasked,
                                       Map<Long, String> photos, Map<Long, String> photosBack) {
        return toVOList(rows, idCardMasked, photos, photosBack, Map.of(), Map.of());
    }

    /**
     * 详情用（企业）：额外带上营业执照与授权委托书。
     *
     * <p>材料是 data URL（单张可到 2MB），只有详情才下发——列表一页 20 行全带上，
     * 响应会直接变成几十 MB，且列表本身只需要"有没有材料"。
     */
    private List<AdminUserVO> toVOList(List<SysUser> rows, Map<Long, String> idCardMasked,
                                       Map<Long, String> photos, Map<Long, String> photosBack,
                                       Map<Long, String> licenses, Map<Long, String> authLetters) {
        if (rows.isEmpty()) return List.of();
        List<Long> ids = rows.stream().map(SysUser::getId).toList();
        String in = placeholders(ids.size());

        Map<Long, Long> leadCounts = countBy(
                "SELECT user_id AS k, COUNT(*) AS c FROM `lead` WHERE deleted = 0 AND user_id IN (" + in + ") GROUP BY user_id",
                ids);
        Map<Long, Long> publishedCounts = countBy(
                "SELECT owner_account_id AS k, COUNT(*) AS c FROM listing WHERE deleted = 0 AND status = 'PUBLISHED'"
                        + " AND owner_account_id IN (" + in + ") GROUP BY owner_account_id",
                ids);
        Map<Long, Long> favoriteCounts = countBy(
                "SELECT user_id AS k, COUNT(*) AS c FROM sys_favorite WHERE user_id IN (" + in + ") GROUP BY user_id",
                ids);
        Map<Long, String> enterpriseRejects = new HashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT user_id AS k, reject_reason AS r FROM sys_enterprise_apply"
                        + " WHERE status = 'REJECTED' AND user_id IN (" + in + ")", ids.toArray())) {
            Object k = row.get("k");
            if (k != null) enterpriseRejects.put(((Number) k).longValue(), (String) row.get("r"));
        }

        List<AdminUserVO> result = new ArrayList<>(rows.size());
        for (SysUser u : rows) {
            long id = u.getId();
            result.add(toVO(u,
                    leadCounts.getOrDefault(id, 0L),
                    publishedCounts.getOrDefault(id, 0L),
                    favoriteCounts.getOrDefault(id, 0L),
                    enterpriseRejects.get(id),
                    idCardMasked.get(id),
                    photos.get(id),
                    photosBack.get(id),
                    licenses.get(id),
                    authLetters.get(id)));
        }
        return result;
    }

    private Map<Long, Long> countBy(String sql, Collection<Long> ids) {
        Map<Long, Long> map = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(sql, ids.toArray())) {
            Object k = row.get("k");
            Object c = row.get("c");
            if (k != null && c != null) map.put(((Number) k).longValue(), ((Number) c).longValue());
        }
        return map;
    }

    private static String placeholders(int n) {
        return String.join(",", java.util.Collections.nCopies(n, "?"));
    }

    /**
     * 列表与详情都不下发完整手机号：前端只做展示，完整值必须走敏感读接口
     * （那里有二次确认、只读拦截、功能开关与 REVEAL 审计）。
     * 对已经脱敏过的值保持幂等，避免误用造成 138****0989 再被截一次。
     */
    private static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) return phone;
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private AdminUserVO toVO(SysUser u, long leadCount, long publishedCount, long favoriteCount,
                             String enterpriseRejectReason, String idCardMasked,
                             String idCardFrontUrl, String idCardBackUrl,
                             String licenseUrl, String authLetterUrl) {
        String displayName = notBlank(u.getCompany()) ? u.getCompany()
                : (notBlank(u.getNickname()) ? u.getNickname() : u.getUsername());
        String status = "NORMAL";
        if (u.getDeleted() != null && u.getDeleted() == 1) {
            status = "DELETED";
        } else if (u.getStatus() != null && u.getStatus() == 0) {
            status = "DISABLED";
        }
        long daysLeft = 0;
        if ("PENDING".equals(u.getCancelStatus()) && u.getCancelRequestedAt() != null) {
            long passed = Duration.between(u.getCancelRequestedAt(), LocalDateTime.now()).toDays();
            daysLeft = Math.max(0, CANCEL_COOLING_DAYS - passed);
        }
        return new AdminUserVO(
                u.getId(), u.getUsername(), displayName, u.getRealName(), maskPhone(u.getPhone()),
                u.getRole(), u.getUserType(), status,
                u.getBanReason(), u.getBannedAt(),
                u.getDeleteReason(), u.getDeletedAt(), u.getCreatedAt(),
                u.getIdentityStatus(), null /* 驳回原因按需在详情里读实名表 */,
                idCardMasked, idCardFrontUrl, idCardBackUrl,
                u.getIdentitySubmittedAt(),
                u.getCompany(), u.getCreditCode(), u.getContactTitle(),
                u.getEnterpriseStatus(), u.getInviteCode(), enterpriseRejectReason,
                licenseUrl, authLetterUrl,
                u.getEnterpriseSubmittedAt(),
                publishedCount, leadCount, favoriteCount,
                u.getCancelStatus() == null ? "NONE" : u.getCancelStatus(),
                u.getCancelReason(), u.getCancelRequestedAt(), u.getCancelReviewRemark(),
                u.getCancelHandledAt(), daysLeft,
                u.getUnbanStatus() == null ? "NONE" : u.getUnbanStatus(),
                u.getUnbanReason(), u.getUnbanRequestedAt(), u.getUnbanRequestedBy(),
                u.getUnbanReviewRemark(),
                u.getLastLoginAt(), u.getLastLoginIp(), u.getFailedAttempts(),
                u.getLockedUntil(), u.getMfaEnabled() != null && u.getMfaEnabled() == 1);
    }

    // ------------------------------------------------------------------
    //  详情
    // ------------------------------------------------------------------

    /** 账号详情：账号本身 + 意向 + 发布 + 收藏 + 浏览记录 + 最近登录 */
    public Map<String, Object> detail(Long id) {
        SysUser u = requireManageable(id);
        IdentityVerify identity = identityMapper.selectOne(
                Wrappers.<IdentityVerify>lambdaQuery().eq(IdentityVerify::getUserId, id));
        // 详情才给脱敏身份证与证件材料：审核抽屉/详情页要看"是不是本人"，列表不需要。
        // 只读账号例外：账号详情里的业务数据（意向/收藏/登录）照常给，但证件照/执照/授权书不下发——
        // 否则演示账号能从详情接口拿到材料地址，绕开 identities/{id}/sensitive 的敏感读管控。
        AdminPrincipal actor = AuthContext.get();
        boolean noMaterial = actor != null && actor.readOnly();
        AdminUserVO vo = toVOList(List.of(u),
                identity == null ? Map.of() : Map.of(id, identity.getIdCardMasked()),
                noMaterial || u.getIdCardFrontUrl() == null ? Map.of() : Map.of(id, u.getIdCardFrontUrl()),
                noMaterial || u.getIdCardBackUrl() == null ? Map.of() : Map.of(id, u.getIdCardBackUrl()),
                noMaterial || u.getLicenseUrl() == null ? Map.of() : Map.of(id, u.getLicenseUrl()),
                noMaterial || u.getAuthLetterUrl() == null ? Map.of() : Map.of(id, u.getAuthLetterUrl())).get(0);
        // 材料查看留痕：只有真正下发材料时才记；只读账号拿不到材料，不记"已查看"的成功日志
        if (!noMaterial) {
            operationLogger.logMaterialView(actor, "账号",
                    "账号 @" + (u.getUsername() == null ? String.valueOf(id) : u.getUsername()),
                    materialKinds(u));
        } else {
            deniedAudit.deny(actor, null, "VIEW_MATERIAL", "材料查看", "查看证件照 / 营业执照",
                    "当前账号为只读权限，不能查看审核材料",
                    "账号 @" + (u.getUsername() == null ? String.valueOf(id) : u.getUsername()));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("account", vo);
        result.put("leads", leadService.myLeads(id));
        result.put("listings", listingService.listMine(id));
        result.put("favorites", listingService.listByIds(favoriteIds(id)));
        result.put("history", listingService.listByIds(historyIds(id)));
        // v5.45：用户侧也有登录日志表了，成功 / 失败都列（不再只给「最近一次」）
        result.put("logins", loginLogService.recent(id, 20));
        return result;
    }

    /** 该账号当前可看的材料类型；全空返回 null（不写空审计） */
    private String materialKinds(SysUser user) {
        java.util.List<String> kinds = new java.util.ArrayList<>();
        if (user.getIdCardFrontUrl() != null && !user.getIdCardFrontUrl().isBlank()) kinds.add("身份证正面");
        if (user.getIdCardBackUrl() != null && !user.getIdCardBackUrl().isBlank()) kinds.add("身份证反面");
        if (user.getLicenseUrl() != null && !user.getLicenseUrl().isBlank()) kinds.add("营业执照");
        if (user.getAuthLetterUrl() != null && !user.getAuthLetterUrl().isBlank()) kinds.add("授权委托书");
        return kinds.isEmpty() ? null : String.join(",", kinds);
    }

    private List<Long> favoriteIds(Long userId) {
        return jdbc.queryForList(
                "SELECT listing_id FROM sys_favorite WHERE user_id = ? ORDER BY id DESC LIMIT 20",
                Long.class, userId);
    }

    private List<Long> historyIds(Long userId) {
        return jdbc.queryForList(
                "SELECT listing_id FROM sys_view_history WHERE user_id = ? ORDER BY viewed_at DESC LIMIT 20",
                Long.class, userId);
    }

    // ------------------------------------------------------------------
    //  封禁 / 解封
    // ------------------------------------------------------------------

    /** @return 连带下架的资产条数（前端要回显"同时下架了几条"） */
    @Transactional
    public int ban(Long id, String reason, boolean offlineAssets) {
        SysUser u = requireManageable(id);
        if (notBlank(reason) == false) {
            throw BusinessException.badRequest("封禁必须填写原因，用户需要知道为什么被处理");
        }
        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, id)
                .set(SysUser::getStatus, 0)
                .set(SysUser::getBanReason, reason.trim())
                .set(SysUser::getBannedAt, LocalDateTime.now())
                .set(SysUser::getBannedBy, currentAccountId())
                // 封禁同时终结未处理的解封申请，避免"刚封就被旧的申请顶回来"
                .set(SysUser::getUnbanStatus, "NONE")
                .set(SysUser::getUnbanReason, null)
                // 会话版本 +1：封禁即刻踢下线，不能等 token 自然过期
                .setSql("token_version = token_version + 1"));
        int offlineCount = offlineAssets ? offlineListings(id, "账号被封禁：" + reason.trim()) : 0;
        pushMessage(id, "账号已被封禁",
                "你的账号因「" + reason.trim() + "」被暂停使用。如有疑问可提交解封申请。", "/my/profile");
        log.info("账号 {} 被 {} 封禁：{}", u.getUsername(), currentAccountId(), reason);
        operationLogger.entry(AuthContext.get(), "账号治理", AuditActions.BAN)
                .target(AuditTarget.ACCOUNT, u.getUsername())
                .detail("封禁原因：" + reason.trim()
                        + (offlineCount > 0 ? "（连带下架资产 " + offlineCount + " 条）" : ""))
                .diff("正常", "已封禁")
                .write();
        return offlineCount;
    }

    @Transactional
    public void unban(Long id) {
        SysUser u = requireManageable(id);
        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, id)
                .set(SysUser::getStatus, 1)
                .set(SysUser::getBanReason, null)
                .set(SysUser::getBannedAt, null)
                .set(SysUser::getFailedAttempts, 0)
                .set(SysUser::getLockedUntil, null)
                .set(SysUser::getUnbanStatus, "APPROVED")
                .set(SysUser::getUnbanHandledAt, LocalDateTime.now()));
        pushMessage(id, "账号已解封", "你的账号已恢复正常，可以继续使用平台功能。", "/my/profile");
        operationLogger.entry(AuthContext.get(), "账号治理", AuditActions.UNBAN)
                .target(AuditTarget.ACCOUNT, u.getUsername())
                .detail("解除封禁，同时清零登录失败次数与锁定时间")
                .diff("已封禁", "正常")
                .write();
    }

    /**
     * 运营管理员代账号发起解封申请（超管复核）。
     *
     * <p>与用户自助申诉（{@code /api/auth/unban-request}）写入的是同一组字段，
     * 后台只认 {@code unban_status = PENDING}，不区分是谁提交的。
     */
    @Transactional
    public void requestUnban(Long id, String reason) {
        SysUser u = requireManageable(id);
        if (u.getStatus() == null || u.getStatus() != 0) {
            throw BusinessException.badRequest("该账号当前不是封禁状态");
        }
        if ("PENDING".equals(u.getUnbanStatus())) {
            throw BusinessException.badRequest("解封申请已提交，等待复核");
        }
        if (!notBlank(reason)) {
            throw BusinessException.badRequest("请填写解封理由");
        }
        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, id)
                .set(SysUser::getUnbanStatus, "PENDING")
                .set(SysUser::getUnbanReason, reason.trim())
                .set(SysUser::getUnbanRequestedAt, LocalDateTime.now())
                .set(SysUser::getUnbanRequestedBy, String.valueOf(currentAccountId()))
                .set(SysUser::getUnbanReviewRemark, null)
                .set(SysUser::getUnbanHandledAt, null));
        operationLogger.entry(AuthContext.get(), "账号治理", "REQUEST_UNBAN")
                .target(AuditTarget.ACCOUNT, u.getUsername())
                .detail("后台代账号发起解封申请：" + reason.trim())
                .diff("已封禁", "解封申请待复核")
                .write();
    }

    /** 解封申请复核 */
    @Transactional
    public void reviewUnban(Long id, boolean approved, String remark) {
        SysUser u = requireManageable(id);
        if (!"PENDING".equals(u.getUnbanStatus())) {
            throw BusinessException.badRequest("该账号没有待复核的解封申请");
        }
        if (approved) {
            unban(id);
        } else {
            userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                    .eq(SysUser::getId, id)
                    .set(SysUser::getUnbanStatus, "REJECTED")
                    .set(SysUser::getUnbanReviewRemark, blankToNull(remark))
                    .set(SysUser::getUnbanHandledAt, LocalDateTime.now()));
            pushMessage(id, "解封申请未通过",
                    notBlank(remark) ? "驳回原因：" + remark.trim() : "你的解封申请未通过。", "/my/profile");
        }
        operationLogger.entry(AuthContext.get(), "账号治理", AuditActions.REVIEW_UNBAN)
                .target(AuditTarget.ACCOUNT, u.getUsername())
                .detail(approved ? "解封申请复核通过"
                        : "解封申请复核驳回" + (notBlank(remark) ? "，原因：" + remark.trim() : ""))
                .diff("解封申请待复核", approved ? "正常" : "已驳回")
                .write();
    }

    // ------------------------------------------------------------------
    //  注销（用户申请 → 复核）
    // ------------------------------------------------------------------

    @Transactional
    public int reviewCancel(Long id, boolean approved, String remark, boolean offlineAssets) {
        SysUser u = requireManageable(id);
        if (!"PENDING".equals(u.getCancelStatus())) {
            throw BusinessException.badRequest("该账号没有待处理的注销申请");
        }
        LocalDateTime now = LocalDateTime.now();
        if (approved) {
            userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                    .eq(SysUser::getId, id)
                    .set(SysUser::getCancelStatus, "APPROVED")
                    .set(SysUser::getCancelHandledAt, now)
                    .set(SysUser::getDeleted, 1)
                    .set(SysUser::getDeletedAt, now)
                    .set(SysUser::getDeleteReason,
                            notBlank(u.getCancelReason()) ? u.getCancelReason() : "用户申请注销")
                    .set(SysUser::getDeletedBy, currentAccountId())
                    .set(SysUser::getStatus, 0)
                    .setSql("token_version = token_version + 1"));
            int offlineCount = offlineAssets ? offlineListings(id, "账号已注销") : 0;
            operationLogger.entry(AuthContext.get(), "账号治理", AuditActions.DELETE_ACCOUNT)
                    .target(AuditTarget.ACCOUNT, u.getUsername())
                    .detail("注销申请复核通过，账号转为已注销"
                            + (offlineCount > 0 ? "（连带下架资产 " + offlineCount + " 条）" : ""))
                    .diff("注销申请待复核", "已注销")
                    .write();
            return offlineCount;
        } else {
            userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                    .eq(SysUser::getId, id)
                    .set(SysUser::getCancelStatus, "REJECTED")
                    .set(SysUser::getCancelReviewRemark, blankToNull(remark))
                    .set(SysUser::getCancelHandledAt, now));
            pushMessage(id, "注销申请未通过",
                    notBlank(remark) ? "驳回原因：" + remark.trim() : "你的注销申请未通过。", "/my/profile");
            operationLogger.entry(AuthContext.get(), "账号治理", AuditActions.REJECT_CANCEL)
                    .target(AuditTarget.ACCOUNT, u.getUsername())
                    .detail("驳回注销申请" + (notBlank(remark) ? "，原因：" + remark.trim() : ""))
                    .diff("注销申请待复核", "已驳回")
                    .write();
            return 0;
        }
    }

    // ------------------------------------------------------------------
    //  删除 / 恢复
    // ------------------------------------------------------------------

    @Transactional
    public int delete(Long id, String reason, boolean offlineAssets) {
        SysUser u = requireManageable(id);
        LocalDateTime now = LocalDateTime.now();
        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, id)
                .set(SysUser::getDeleted, 1)
                .set(SysUser::getDeletedAt, now)
                .set(SysUser::getDeleteReason, notBlank(reason) ? reason.trim() : "后台删除")
                .set(SysUser::getDeletedBy, currentAccountId())
                .set(SysUser::getStatus, 0)
                .setSql("token_version = token_version + 1"));
        int offlineCount = offlineAssets ? offlineListings(id, "账号已注销") : 0;
        operationLogger.entry(AuthContext.get(), "账号治理", AuditActions.DELETE_ACCOUNT)
                .target(AuditTarget.ACCOUNT, u.getUsername())
                .detail("删除账号（逻辑删除，历史记录保留）"
                        + (notBlank(reason) ? "；原因：" + reason.trim() : "")
                        + (offlineCount > 0 ? "（连带下架资产 " + offlineCount + " 条）" : ""))
                .diff("正常", "已删除")
                .write();
        return offlineCount;
    }

    @Transactional
    public void restore(Long id) {
        SysUser u = userMapper.selectByIdIncludingDeleted(id);
        if (u == null) throw BusinessException.notFound("账号不存在");
        if (u.getDeleted() == null || u.getDeleted() != 1) {
            throw BusinessException.badRequest("该账号未注销，无需恢复");
        }
        if (ROLE_ADMIN.equals(u.getRole())) {
            throw BusinessException.forbidden("管理员账号请在「系统管理 → 管理员」里治理");
        }
        // 裸 SQL：@TableLogic 会给 update 自动补 deleted = 0，恢复 deleted = 1 的行永远匹配不上
        userMapper.restoreById(id);
        pushMessage(id, "账号已恢复", "你的账号已恢复正常，可以重新登录使用。", "/my/profile");
        operationLogger.entry(AuthContext.get(), "账号治理", AuditActions.RESTORE_ACCOUNT)
                .target(AuditTarget.ACCOUNT, u.getUsername())
                .detail("恢复已注销账号")
                .diff("已注销", "正常")
                .write();
    }

    // ------------------------------------------------------------------
    //  站内信
    // ------------------------------------------------------------------

    /**
     * 后台给单个账号发站内信。
     *
     * <p>刻意做成「一次一个账号」：批量群发要走列表工具栏，且必须能看到发送记录，
     * 否则运营在操作列顺手点一下就发出去一条，事后查不到发给了谁。
     */
    public void sendMessage(Long id, String title, String content, String type) {
        SysUser u = requireManageable(id);
        if (!notBlank(title) || !notBlank(content)) {
            throw BusinessException.badRequest("标题与内容不能为空");
        }
        pushMessage(u.getId(), title.trim(), content.trim(), "/my/messages",
                notBlank(type) ? type.trim() : SysMessage.TYPE_SYSTEM);
        operationLogger.entry(AuthContext.get(), "账号治理", AuditActions.SEND_MESSAGE)
                .target(AuditTarget.ACCOUNT, u.getUsername())
                .detail("发送站内信：" + title.trim())
                .diff("未发送", "站内信已送达")
                .write();
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    /** 取账号并校验可治理：管理员账号一律拒绝，避免绕过管理员治理页 */
    private SysUser requireManageable(Long id) {
        SysUser u = id == null ? null : userMapper.selectByIdIncludingDeleted(id);
        if (u == null) throw BusinessException.notFound("账号不存在");
        if (ROLE_ADMIN.equals(u.getRole())) {
            throw BusinessException.forbidden("管理员账号请在「系统管理 → 管理员」里治理");
        }
        return u;
    }

    /** 封禁 / 注销时连带下架其在售资产，返回下架条数 */
    private int offlineListings(Long ownerId, String reason) {
        List<Listing> online = listingMapper.selectList(Wrappers.<Listing>lambdaQuery()
                .eq(Listing::getOwnerAccountId, ownerId)
                .in(Listing::getStatus, Set.of("PUBLISHED", "PENDING_REVIEW", "LOCKED")));
        for (Listing listing : online) {
            listingMapper.update(null, Wrappers.<Listing>lambdaUpdate()
                    .eq(Listing::getId, listing.getId())
                    .set(Listing::getStatus, "OFFLINE")
                    .set(Listing::getOfflineReason, reason)
                    .set(Listing::getOfflineAt, LocalDateTime.now()));
        }
        if (!online.isEmpty()) {
            log.info("账号 {} 的 {} 条资产连带下架（{}）", ownerId, online.size(), reason);
        }
        return online.size();
    }

    private void pushMessage(Long userId, String title, String content, String link) {
        pushMessage(userId, title, content, link, SysMessage.TYPE_SYSTEM);
    }

    private void pushMessage(Long userId, String title, String content, String link, String type) {
        SysMessage message = new SysMessage();
        message.setUserId(userId);
        message.setMsgType(type);
        message.setTitle(title);
        message.setContent(content);
        message.setLink(link);
        message.setIsRead(0);
        messageMapper.insert(message);
    }

    private Long currentAccountId() {
        AdminPrincipal principal = AuthContext.get();
        return principal == null ? null : principal.accountId();
    }

    private static boolean notBlank(String v) {
        return v != null && !v.isBlank();
    }

    private static String blankToNull(String v) {
        return notBlank(v) ? v.trim() : null;
    }
}
