package com.asset.module.admin.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.admin.dto.AdminAccountVO;
import com.asset.module.admin.dto.AdminCreateRequest;
import com.asset.module.admin.dto.AdminUpdateRequest;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.auth.service.MfaService;
import com.asset.module.system.entity.SecurityPolicy;
import com.asset.module.system.mapper.SecurityPolicyMapper;
import com.asset.security.AdminPermission;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理员账号治理（后台「系统管理 → 管理员」）。
 *
 * <p>层级规则（与前端一致，但**服务端是唯一生效的那一份**）：
 * <ul>
 *   <li><b>SYSTEM</b>：唯一、受保护。他人不可变更；本人只能改自己的显示名 / 手机号 / 密码；</li>
 *   <li><b>SUPER</b>：业务最高权限，只能管理 ADMIN，不能新增或变更同级；</li>
 *   <li><b>ADMIN</b>：只能用业务功能，进不了本页。</li>
 * </ul>
 *
 * <p>为什么这些规则必须写在服务端：前端 `canManage()` 只决定按钮显不显示。
 * 直接用 curl 调 {@code PUT /api/admin/accounts/1} 就能绕过所有前端判断——
 * docs/06 §9.7 已经把这个坑写死了，这里不能再犯。
 */
@Service
public class AdminAccountService {

    private static final Logger log = LoggerFactory.getLogger(AdminAccountService.class);

    private static final String ROLE_ADMIN = "ADMIN";
    private static final String ADMIN_ROLE_SYSTEM = "SYSTEM";
    private static final String ADMIN_ROLE_SUPER = "SUPER";
    private static final String ADMIN_ROLE_NORMAL = "ADMIN";

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final SysUserMapper userMapper;
    private final SecurityPolicyMapper policyMapper;
    private final PasswordEncoder passwordEncoder;
    private final AdminOperationLogger opLogger;
    private final ObjectMapper objectMapper;
    private final MfaService mfaService;
    /** 信任设备：改密/删号后必须作废，否则"密码失效了、免密还在" */
    private final com.asset.module.auth.service.TrustedDeviceService trustedDevices;
    private final JdbcTemplate jdbcTemplate;

    public AdminAccountService(SysUserMapper userMapper,
                               SecurityPolicyMapper policyMapper,
                               PasswordEncoder passwordEncoder,
                               AdminOperationLogger opLogger,
                               ObjectMapper objectMapper,
                               MfaService mfaService,
                               com.asset.module.auth.service.TrustedDeviceService trustedDevices,
                               JdbcTemplate jdbcTemplate) {
        this.userMapper = userMapper;
        this.policyMapper = policyMapper;
        this.passwordEncoder = passwordEncoder;
        this.opLogger = opLogger;
        this.objectMapper = objectMapper;
        this.mfaService = mfaService;
        this.trustedDevices = trustedDevices;
        this.jdbcTemplate = jdbcTemplate;
    }

    // ------------------------------------------------------------------
    //  查询
    // ------------------------------------------------------------------

    /** 管理员列表：SYSTEM 在最前，其后 SUPER、ADMIN */
    public List<AdminAccountVO> list() {
        AdminPrincipal me = requireManager();
        List<SysUser> rows = userMapper.selectList(
                Wrappers.<SysUser>lambdaQuery().eq(SysUser::getRole, ROLE_ADMIN));
        List<AdminAccountVO> result = new ArrayList<>(rows.size());
        for (SysUser row : rows) {
            result.add(toVO(row));
        }
        result.sort(Comparator
                .comparingInt((AdminAccountVO v) -> roleWeight(v.adminRole()))
                .thenComparing(AdminAccountVO::id));
        log.debug("管理员 {} 查询管理员列表，共 {} 条", me.username(), result.size());
        return result;
    }

    // ------------------------------------------------------------------
    //  新增
    // ------------------------------------------------------------------

    @Transactional
    public Long create(AdminCreateRequest req) {
        AdminPrincipal me = requireManager();

        String username = req.username() == null ? "" : req.username().trim();
        String nickname = req.nickname() == null ? "" : req.nickname().trim();
        String role = req.adminRole() == null ? "" : req.adminRole().trim().toUpperCase();

        if (nickname.isEmpty()) {
            throw BusinessException.badRequest("请填写显示名称");
        }
        if (!ADMIN_ROLE_SUPER.equals(role) && !ADMIN_ROLE_NORMAL.equals(role)) {
            // SYSTEM 唯一且不可新增：它只能由部署时的初始化脚本写入
            throw BusinessException.badRequest(
                    ADMIN_ROLE_SYSTEM.equals(role)
                            ? "系统管理员账号唯一且受保护，不能新增"
                            : "管理员层级不合法");
        }
        if (ADMIN_ROLE_SUPER.equals(role) && !me.isSystem()) {
            throw BusinessException.forbidden("只有系统管理员可以新增超级管理员");
        }
        if (userMapper.selectByUsernameIncludingDeleted(username) != null) {
            throw BusinessException.badRequest("该用户名已被占用");
        }
        assertPasswordPolicy(req.password());

        SysUser user = new SysUser();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode(req.password()));
        user.setNickname(nickname);
        user.setPhone(blankToNull(req.phone()));
        user.setRole(ROLE_ADMIN);
        user.setUserType("PERSONAL");
        user.setAdminRole(role);
        user.setEnterpriseStatus("NONE");
        user.setIdentityStatus("NONE");
        user.setStatus(1);
        user.setDeleted(0);
        user.setMfaEnabled(1);
        user.setFailedAttempts(0);

        if (ADMIN_ROLE_NORMAL.equals(role)) {
            // SYSTEM 可授予任意模块；SUPER 管理自己创建/分管的运营管理员，
            // 也能定制业务模块，但**不能把「管理员治理」授予别人**（否则能反向管理超管）。
            List<String> permissions = req.permissions() == null
                    ? AdminAccountVO.defaultPermissions()
                    : sanitizePermissionsFor(me, req.permissions());
            user.setPermissionsJson(writeJson(permissions));
            user.setReadOnly(Boolean.TRUE.equals(req.readOnly()) ? 1 : 0);
            user.setPermissionExpireAt(parseExpireAt(req.permissionExpireAt()));
            user.setScopeRegions(req.scopeRegions() == null || req.scopeRegions().isEmpty()
                    ? null : writeJson(req.scopeRegions()));
        } else {
            // SUPER 不受模块表约束，字段留空即"全量"
            user.setReadOnly(0);
        }

        userMapper.insert(user);
        opLogger.entry(me, "管理员", "CREATE_ADMIN")
                .target("管理员", username)
                .detail("新增管理员，层级：" + roleLabel(role))
                .diff("无此账号", "已创建（" + roleLabel(role) + "）")
                .write();
        return user.getId();
    }

    // ------------------------------------------------------------------
    //  修改
    // ------------------------------------------------------------------

    /** 本次请求实际改了哪些字段（null = 不改，空数组才是清空） */
    private String changedFields(AdminUpdateRequest req) {
        StringBuilder sb = new StringBuilder();
        if (req.nickname() != null) sb.append("显示名 ");
        if (req.phone() != null) sb.append("手机号 ");
        if (req.adminRole() != null) sb.append("权限层级 ");
        if (req.permissions() != null) sb.append("模块权限 ");
        if (req.permissionExpireAt() != null) sb.append("授权到期 ");
        if (req.readOnly() != null) sb.append("只读标记 ");
        if (req.scopeRegions() != null) sb.append("数据范围 ");
        return sb.length() == 0 ? "（无有效字段）" : sb.toString().trim();
    }

    private String beforeSnapshot(SysUser target, AdminUpdateRequest req) {
        StringBuilder sb = new StringBuilder();
        if (req.adminRole() != null && !req.adminRole().equals(target.getAdminRole())) {
            sb.append("层级=").append(target.getAdminRole()).append(" ");
        }
        if (req.permissions() != null) {
            sb.append("权限=").append(target.getPermissionsJson() == null ? "默认" : target.getPermissionsJson()).append(" ");
        }
        return sb.length() == 0 ? "修改前" : sb.toString().trim();
    }

    private String afterSnapshot(AdminUpdateRequest req) {
        StringBuilder sb = new StringBuilder();
        if (req.adminRole() != null) sb.append("层级=").append(req.adminRole()).append(" ");
        if (req.permissions() != null) {
            sb.append("权限=").append(req.permissions().isEmpty() ? "[]（全部撤销）" : writeJson(req.permissions())).append(" ");
        }
        return sb.length() == 0 ? "修改后" : sb.toString().trim();
    }

    @Transactional
    public void update(Long id, AdminUpdateRequest req) {
        AdminPrincipal me = requireManager();
        SysUser target = requireAdmin(id);
        boolean self = target.getId().equals(me.accountId());

        // 系统管理员账号：本人可维护资料；他人一律不可变更
        assertCanManage(me, target, true);

        boolean touchesPermission = req.permissions() != null
                || req.permissionExpireAt() != null
                || req.readOnly() != null
                || req.scopeRegions() != null;
        if (touchesPermission) {
            if (!me.isSystem() && !me.isSuper()) {
                throw BusinessException.forbidden("只有系统管理员或超级管理员可以调整权限与数据范围");
            }
            // 超级管理员只能给自己分管的运营管理员授权，不能碰 SYSTEM / 同级 SUPER
            if (me.isSuper() && !ADMIN_ROLE_NORMAL.equals(target.getAdminRole())) {
                throw BusinessException.forbidden("超级管理员只能调整运营管理员的权限");
            }
        }

        // 敏感操作二次验证：改昵称看似"轻"，但改层级/权限是实打实的提权入口，
        // 分开做两套规则只会让人挑软柿子走，所以编辑统一要求口令（策略关闭时内部放行）。
        mfaService.verifySensitive(me, req.mfaCode());

        LambdaUpdateWrapper<SysUser> update = Wrappers.lambdaUpdate();
        update.eq(SysUser::getId, id);
        boolean changed = false;

        if (req.nickname() != null) {
            String nickname = req.nickname().trim();
            if (nickname.isEmpty()) throw BusinessException.badRequest("显示名称不能为空");
            update.set(SysUser::getNickname, nickname);
            changed = true;
        }
        if (req.phone() != null) {
            String phone = req.phone().trim();
            if (!phone.isEmpty() && !phone.matches("^1[3-9]\\d{9}$")) {
                throw BusinessException.badRequest("手机号格式不正确");
            }
            update.set(SysUser::getPhone, phone.isEmpty() ? null : phone);
            changed = true;
        }
        if (req.adminRole() != null) {
            String role = req.adminRole().trim().toUpperCase();
            // 层级变更只允许 SYSTEM 授予 SUPER，且 SYSTEM 自身层级不可变
            if (ADMIN_ROLE_SYSTEM.equals(target.getAdminRole()) && !ADMIN_ROLE_SYSTEM.equals(role)) {
                throw BusinessException.badRequest("系统管理员层级不可变更");
            }
            if (ADMIN_ROLE_SYSTEM.equals(role) && !self) {
                throw BusinessException.badRequest("系统管理员层级不能通过编辑授予");
            }
            if (ADMIN_ROLE_SUPER.equals(role) && !me.isSystem()) {
                throw BusinessException.forbidden("只有系统管理员可以设置超级管理员层级");
            }
            if (ADMIN_ROLE_NORMAL.equals(role) && ADMIN_ROLE_SUPER.equals(target.getAdminRole())
                    && userMapper.countSuperAdmins() <= 1) {
                throw BusinessException.badRequest("至少需要保留一名超级管理员");
            }
            update.set(SysUser::getAdminRole, role);
            changed = true;
        }
        if (req.permissions() != null) {
            update.set(SysUser::getPermissionsJson, writeJson(sanitizePermissionsFor(me, req.permissions())));
            changed = true;
        }
        if (req.permissionExpireAt() != null) {
            update.set(SysUser::getPermissionExpireAt, parseExpireAt(req.permissionExpireAt()));
            changed = true;
        }
        if (req.readOnly() != null) {
            update.set(SysUser::getReadOnly, req.readOnly() ? 1 : 0);
            changed = true;
        }
        if (req.scopeRegions() != null) {
            update.set(SysUser::getScopeRegions, req.scopeRegions().isEmpty()
                    ? null : writeJson(req.scopeRegions()));
            changed = true;
        }

        if (!changed) return;
        userMapper.update(null, update);
        opLogger.entry(me, "管理员", "UPDATE_ADMIN")
                .target("管理员", target.getUsername())
                .detail("修改管理员资料 / 权限：" + changedFields(req))
                .diff(beforeSnapshot(target, req), afterSnapshot(req))
                .write();
    }

    // ------------------------------------------------------------------
    //  停用 / 启用
    // ------------------------------------------------------------------

    @Transactional
    public void toggle(Long id, boolean enabled) {
        AdminPrincipal me = requireManager();
        SysUser target = requireAdmin(id);
        assertCanManage(me, target, false);
        if (target.getId().equals(me.accountId())) {
            throw BusinessException.forbidden("不能停用当前登录的账号");
        }
        if (!enabled && ADMIN_ROLE_SUPER.equals(target.getAdminRole())
                && userMapper.countActiveSuperAdmins() <= 1) {
            throw BusinessException.badRequest("至少需要保留一名启用状态的超级管理员");
        }

        LambdaUpdateWrapper<SysUser> update = Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, id)
                .set(SysUser::getStatus, enabled ? 1 : 0);
        if (!enabled) {
            // 停用同时清掉锁定状态：否则重新启用后还挂着上次的临时锁定，用户以为没生效
            update.set(SysUser::getFailedAttempts, 0).set(SysUser::getLockedUntil, null);
        }
        userMapper.update(null, update);
        opLogger.entry(me, "管理员", "TOGGLE_ADMIN")
                .target("管理员", target.getUsername())
                .detail((enabled ? "启用" : "停用") + "管理员账号"
                        + (enabled ? "" : "（同时清零登录失败次数与锁定时间）"))
                .diff(enabled ? "已停用" : "启用中", enabled ? "启用中" : "已停用")
                .write();
    }

    // ------------------------------------------------------------------
    //  强制停用（超级管理员每日额度）
    // ------------------------------------------------------------------

    /**
     * 今日强制停用额度。
     *
     * <p>额度按「操作人 + 自然日」计，**数据源是审计表**而不是内存或 localStorage：
     * 计数必须能被复核、重启不能归零、也不能靠清缓存刷额度。
     * 系统管理员本来就能直接停用，返回 {@code limit = -1} 表示不受限。
     */
    public Map<String, Object> forceDisableQuota(AdminPrincipal me) {
        if (me == null) throw BusinessException.unauthorized("登录状态已失效，请重新登录");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("date", LocalDate.now().toString());
        if (me.isSystem()) {
            data.put("limit", -1);
            data.put("used", 0);
            data.put("remaining", -1);
            data.put("enabled", true);
            return data;
        }
        int limit = forceDisableLimit();
        int used = usedForceDisableToday(me.accountId());
        data.put("limit", limit);
        data.put("used", used);
        data.put("remaining", Math.max(0, limit - used));
        data.put("enabled", limit > 0);
        return data;
    }

    /**
     * 强制停用（免复核，占用当日额度，必须留审计）。
     *
     * <p>只给超级管理员：系统管理员本来就直接停用（{@code PATCH /status}），
     * 运营管理员没有管理管理员的入口。额度在服务端判定——前端的计数器只是展示，
     * 清 localStorage、直接 curl 都绕不过去。
     */
    @Transactional
    public Map<String, Object> forceDisable(Long id, AdminPrincipal me) {
        if (me == null) throw BusinessException.unauthorized("登录状态已失效，请重新登录");
        if (!me.isSuper()) {
            throw BusinessException.forbidden(me.isSystem()
                    ? "系统管理员可直接停用，无需使用强制停用"
                    : "只有超级管理员可以使用强制停用");
        }
        SysUser target = requireAdmin(id);
        assertCanManage(me, target, false);
        if (target.getStatus() != null && target.getStatus() == 0) {
            throw BusinessException.badRequest("该管理员已是停用状态");
        }

        int limit = forceDisableLimit();
        if (limit <= 0) {
            throw BusinessException.forbidden("当前安全策略已关闭强制停用，请提交敏感操作复核");
        }
        int used = usedForceDisableToday(me.accountId());
        if (used >= limit || !consumeForceDisableQuota(me, limit)) {
            // 条件自增兜住并发：两个请求同时进来只有一个能拿到额度
            throw BusinessException.forbidden(
                    "今日强制停用次数已用完（" + limit + " 次），请提交敏感操作复核");
        }

        // 停用 + 踢下线一次写完：分两条 update 会出现"已停用但旧 token 还能用"的中间态
        int rows = userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, id)
                .set(SysUser::getStatus, 0)
                .set(SysUser::getFailedAttempts, 0)
                .set(SysUser::getLockedUntil, null)
                .setSql("token_version = token_version + 1"));
        if (rows == 0) {
            // 事务回滚会把刚占用的额度一起退掉
            throw BusinessException.badRequest("该管理员状态已变化，请刷新后重试");
        }

        int seq = used + 1;
        opLogger.log(me, "管理员", "FORCE_DISABLE_ADMIN", "管理员", target.getUsername(),
                "强制停用管理员 " + target.getUsername()
                        + "（今日第 " + seq + "/" + limit + " 次，免复核，仅留日志）",
                "今日额度 " + seq + "/" + limit + "，免复核",
                "启用中", "已停用（今日第 " + seq + "/" + limit + " 次）");
        log.info("管理员 {} 强制停用 {}（今日第 {}/{} 次）", me.username(), target.getUsername(), seq, limit);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("date", LocalDate.now().toString());
        data.put("limit", limit);
        data.put("used", seq);
        data.put("remaining", Math.max(0, limit - seq));
        data.put("enabled", true);
        return data;
    }

    private int forceDisableLimit() {
        SecurityPolicy policy = policyMapper.selectById(1L);
        if (policy == null || policy.getForceDisableDailyLimit() == null) return 0;
        return Math.max(0, policy.getForceDisableDailyLimit());
    }

    /** 今日已用次数（`sys_force_disable_usage` 按「账号 + 自然日」一行，跨天自然从 0 开始） */
    private int usedForceDisableToday(Long accountId) {
        if (accountId == null) return 0;
        List<Integer> rows = jdbcTemplate.query(
                "SELECT used_count FROM sys_force_disable_usage"
                        + " WHERE account_id = ? AND usage_date = CURDATE()",
                (rs, i) -> rs.getInt(1), accountId);
        return rows.isEmpty() ? 0 : rows.get(0);
    }

    /**
     * 占用一次额度。
     *
     * <p>用「条件自增」而不是「先查再更新」：两个人同时点强制停用，
     * 先查后改会让两人都通过检查、把当日额度用超。这里把上限写进 UPDATE 条件，
     * 返回 0 行即代表已满额（MySQL 该语句返回 0 表示值未变化）。
     */
    private boolean consumeForceDisableQuota(AdminPrincipal me, int limit) {
        int affected = jdbcTemplate.update(
                "INSERT INTO sys_force_disable_usage (account_id, usage_date, used_count)"
                        + " VALUES (?, CURDATE(), 1)"
                        + " ON DUPLICATE KEY UPDATE used_count = IF(used_count < ?, used_count + 1, used_count)",
                me.accountId(), limit);
        return affected > 0;
    }

    // ------------------------------------------------------------------
    //  重置密码
    // ------------------------------------------------------------------

    @Transactional
    public void resetPassword(Long id, String password, String mfaCode) {
        AdminPrincipal me = requireManager();
        SysUser target = requireAdmin(id);
        assertCanManage(me, target, true);

        // 先校验密码格式再要动态口令：格式不对时不该先让用户去翻手机
        assertPasswordPolicy(password);

        // 敏感操作二次验证：策略开启时必须给有效 TOTP；未绑定直接拒绝（失败闭合），
        // 不能"没传 mfaCode 就跳过"——那等于这个开关对现实中的账号永不生效
        mfaService.verifySensitive(me, mfaCode);
        applyResetPassword(id, password, me, target);
    }

    /**
     * 重置密码的**执行体**：不校验 MFA / 双人复核开关。
     *
     * <p>只给复核执行器用（审批已通过，操作人与复核人分离已在审批侧校验）。
     * 若这里再走一遍 {@code resetPassword}，就会变成"批准后还要再批一次"的死循环。
     */
    @Transactional
    public void resetPasswordDirect(Long id, String password, AdminPrincipal actor) {
        SysUser target = requireAdmin(id);
        applyResetPassword(id, password, actor, target);
    }

    private void applyResetPassword(Long id, String password, AdminPrincipal actor, SysUser target) {
        assertPasswordPolicy(password);
        LambdaUpdateWrapper<SysUser> update = Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, id)
                .set(SysUser::getPassword, passwordEncoder.encode(password))
                .set(SysUser::getFailedAttempts, 0)
                .set(SysUser::getLockedUntil, null)
                // 会话版本 +1：被重置密码的账号必须重新登录（否则旧 token 仍可操作）
                .setSql("token_version = token_version + 1")
                // 重置密码也算一次轮换：否则刚重置完仍显示"密码已过期"
                .set(SysUser::getPasswordChangedAt, LocalDateTime.now());
        userMapper.update(null, update);
        // 密码已变：这台账号的免密设备一律作废，否则旧设备还能免二次验证
        trustedDevices.revokeAll(id, "管理员重置密码");
        opLogger.entry(actor, "管理员", "RESET_ADMIN_PWD")
                .target("管理员", "管理员 @" + target.getUsername())
                .detail("重置管理员密码（旧密码立即失效）")
                .diff("原密码可用", "新密码生效 / 旧 token 失效")
                .write();
    }

    // ------------------------------------------------------------------
    //  删除（逻辑删除）
    // ------------------------------------------------------------------

    /**
     * 删除管理员（逻辑删除）。
     *
     * <p>为什么要动态口令：删除是不可逆的权限变更，账号一旦删除就登录不了，
     * 且历史上"盗号后删掉同僚、让对方无法交接"是最常见的内鬼操作。
     * 这里和重置密码保持同一口径——**策略开启时必须二次验证**，
     * 并且校验放在层级/自身/最后一个超管这些"注定失败"的判断之后：
     * 请求本来就该被拒时，不该先让用户去翻手机。
     */
    @Transactional
    public void delete(Long id, String mfaCode) {
        AdminPrincipal me = requireManager();
        SysUser target = requireAdmin(id);
        assertDeletable(me, target);
        // 敏感操作二次验证（策略关闭时内部直接放行；未绑定则 403 提示去绑定）
        mfaService.verifySensitive(me, mfaCode);
        applyDelete(me, target);
    }

    /**
     * 删除的**执行体**：不再校验动态口令。
     *
     * <p>只给复核执行器用（`ApprovalService` 在批准时调用）：发起复核那一刻已经
     * 校验过二次验证，审批人再验一次就变成"批完还要批"，与
     * {@code resetPasswordDirect} 是同一个理由。
     */
    @Transactional
    public void deleteDirect(Long id) {
        AdminPrincipal me = requireManager();
        SysUser target = requireAdmin(id);
        assertDeletable(me, target);
        applyDelete(me, target);
    }

    /** 删除前必须先过的硬性判断：可管理、不能删自己、不能删掉最后一个超管 */
    private void assertDeletable(AdminPrincipal me, SysUser target) {
        assertCanManage(me, target, false);
        if (target.getId().equals(me.accountId())) {
            throw BusinessException.forbidden("不能删除当前登录的账号");
        }
        if (ADMIN_ROLE_SUPER.equals(target.getAdminRole()) && userMapper.countSuperAdmins() <= 1) {
            throw BusinessException.badRequest("至少需要保留一名超级管理员");
        }
    }

    private void applyDelete(AdminPrincipal me, SysUser target) {
        // 逻辑删除：历史操作日志还需要能关联到这个账号。
        // 注意用户名仍被 uk_username 占用（不会释放给他人注册），这是刻意的防冒用策略。
        LambdaUpdateWrapper<SysUser> update = Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, target.getId())
                .set(SysUser::getDeleted, 1)
                .set(SysUser::getDeletedAt, LocalDateTime.now())
                .set(SysUser::getDeleteReason, "管理员删除")
                .set(SysUser::getDeletedBy, me.accountId())
                .set(SysUser::getStatus, 0);
        userMapper.update(null, update);
        trustedDevices.revokeAll(target.getId(), "账号已删除");
        opLogger.entry(me, "管理员", "DELETE_ADMIN")
                .target("管理员", "管理员 @" + target.getUsername())
                .detail("删除管理员（二次验证通过，历史日志保留）")
                .diff("启用中", "已删除（无法登录）")
                .write();
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    /** 当前操作人必须是 SYSTEM / SUPER，否则一律 403 */
    private AdminPrincipal requireManager() {
        AdminPrincipal me = AuthContext.get();
        if (me == null) {
            throw BusinessException.unauthorized("登录状态已失效，请重新登录");
        }
        if (!me.isSystem() && !me.isSuper()) {
            throw BusinessException.forbidden("无权管理管理员账号");
        }
        return me;
    }

    private SysUser requireAdmin(Long id) {
        SysUser user = id == null ? null : userMapper.selectById(id);
        if (user == null || !ROLE_ADMIN.equals(user.getRole())) {
            throw BusinessException.notFound("管理员不存在");
        }
        return user;
    }

    /**
     * 层级保护。
     *
     * @param allowSelfProfile SYSTEM 本人维护自己的资料 / 密码时为 true；
     *                         停用、删除一律 false（自己当然不能停用自己）
     */
    private void assertCanManage(AdminPrincipal me, SysUser target, boolean allowSelfProfile) {
        boolean self = target.getId().equals(me.accountId());
        if (ADMIN_ROLE_SYSTEM.equals(target.getAdminRole())) {
            if (self && allowSelfProfile) return;
            throw BusinessException.forbidden(self
                    ? "系统管理员不能停用或删除自己的账号"
                    : "系统管理员账号受保护，不可变更");
        }
        if (self) {
            throw BusinessException.forbidden("不能操作当前登录的账号");
        }
        if (ADMIN_ROLE_SUPER.equals(target.getAdminRole()) && !me.isSystem()) {
            throw BusinessException.forbidden("只有系统管理员可以管理超级管理员");
        }
    }

    /**
     * 密码强度：读 {@code sys_security_policy}，不写死在代码里。
     * 缺行时按 8 位 + 必须复杂度兜底，保证不会因为配置缺失而允许弱密码。
     */
    private void assertPasswordPolicy(String password) {
        // 规则统一在 PasswordRules：注册、管理员重置、密码找回共用一套，避免三处漂移
        SecurityPolicy policy = policyMapper.selectById(1L);
        com.asset.common.util.PasswordRules.assertStrong(
                password,
                policy == null ? null : policy.getPasswordMinLength(),
                policy == null ? null : policy.getRequireComplexity() == null
                        ? null : policy.getRequireComplexity() == 1);
    }

    /** 只接受已知权限点；未知的丢弃而不是报错（前端常量与后端枚举短暂不同步时不至于整页不可用） */
    private List<String> sanitizePermissions(List<String> input) {
        List<String> result = new ArrayList<>();
        for (String name : input) {
            if (name == null) continue;
            try {
                result.add(AdminPermission.valueOf(name.trim()).name());
            } catch (IllegalArgumentException e) {
                log.warn("忽略未知权限点：{}", name);
            }
        }
        return result;
    }

    /** SUPER 不得把「管理员治理」授予别人：那会让运营管理员反过来管理超级管理员 */
    private List<String> sanitizePermissionsFor(AdminPrincipal me, List<String> input) {
        List<String> result = sanitizePermissions(input);
        if (!me.isSystem()) {
            result.remove(AdminPermission.ADMIN.name());
        }
        return result;
    }

    /** 到期时间：只填日期时按当天 23:59:59 截止（与前端 normalizeExpireAt 一致） */
    private LocalDateTime parseExpireAt(String value) {
        if (value == null) return null;
        String text = value.trim();
        if (text.isEmpty()) return null;
        try {
            if (text.length() <= 10) {
                return LocalDate.parse(text).atTime(LocalTime.of(23, 59, 59));
            }
            return LocalDateTime.parse(text, DATE_TIME);
        } catch (Exception e) {
            throw BusinessException.badRequest("授权到期时间格式不正确，应为 yyyy-MM-dd");
        }
    }

    private AdminAccountVO toVO(SysUser u) {
        List<String> permissions = parseStringList(u.getPermissionsJson());
        boolean isTop = ADMIN_ROLE_SYSTEM.equals(u.getAdminRole()) || ADMIN_ROLE_SUPER.equals(u.getAdminRole());
        boolean expired = u.getPermissionExpireAt() != null
                && LocalDateTime.now().isAfter(u.getPermissionExpireAt());

        List<String> effective;
        if (isTop) {
            effective = Arrays.stream(AdminPermission.values()).map(Enum::name).toList();
        } else if (expired) {
            effective = List.of();
        } else if (u.getPermissionsJson() == null || u.getPermissionsJson().isBlank()) {
            // 未配置才给默认值；显式写入的 [] 是「撤销全部权限」，必须如实展示，
            // 否则页面显示一堆权限、点下去全是 403，看起来就像"授权没生效"
            effective = AdminAccountVO.defaultPermissions();
        } else {
            effective = permissions;
        }

        return new AdminAccountVO(
                u.getId(),
                u.getUsername(),
                u.getCompany() != null && !u.getCompany().isBlank() ? u.getCompany() : u.getNickname(),
                u.getRealName(),
                u.getPhone(),
                u.getRole(),
                u.getAdminRole(),
                permissions,
                effective,
                expired,
                u.getPermissionExpireAt(),
                u.getReadOnly() != null && u.getReadOnly() == 1,
                parseStringList(u.getScopeRegions()),
                u.getLastLoginAt(),
                u.getLastLoginIp(),
                u.getFailedAttempts(),
                u.getLockedUntil(),
                u.getMfaEnabled() == null || u.getMfaEnabled() == 1,
                false,
                AdminAccountVO.statusOf(u),
                u.getBanReason(),
                null,
                u.getIdentityStatus(),
                u.getEnterpriseStatus(),
                "NONE",
                u.getCreatedAt()
        );
    }

    private List<String> parseStringList(String jsonText) {
        if (jsonText == null || jsonText.isBlank()) return List.of();
        try {
            return objectMapper.readValue(jsonText, new TypeReference<List<String>>() { });
        } catch (Exception e) {
            log.warn("JSON 字段解析失败，按空处理：{}", jsonText);
            return List.of();
        }
    }

    private String writeJson(List<String> values) {
        try {
            return objectMapper.writeValueAsString(values);
        } catch (Exception e) {
            throw BusinessException.badRequest("权限数据格式不正确");
        }
    }

    private static int roleWeight(String adminRole) {
        if (ADMIN_ROLE_SYSTEM.equals(adminRole)) return 0;
        if (ADMIN_ROLE_SUPER.equals(adminRole)) return 1;
        return 2;
    }

    private static String roleLabel(String adminRole) {
        if (ADMIN_ROLE_SYSTEM.equals(adminRole)) return "系统管理员";
        if (ADMIN_ROLE_SUPER.equals(adminRole)) return "超级管理员";
        return "运营管理员";
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 权限体检：全部按库里的账号现算，前端只读结果。
     *
     * <p>结论全部按库里的真实账号现算，运营可据此直接做账号治理。
     */
    public List<Map<String, Object>> health() {
        List<SysUser> admins = userMapper.selectList(
                Wrappers.<SysUser>lambdaQuery().eq(SysUser::getRole, ROLE_ADMIN));
        List<Map<String, Object>> items = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();

        long seniors = admins.stream()
                .filter(u -> ADMIN_ROLE_SYSTEM.equals(u.getAdminRole()) || ADMIN_ROLE_SUPER.equals(u.getAdminRole()))
                .filter(u -> u.getStatus() == null || u.getStatus() == 1)
                .count();
        if (seniors < 2) {
            items.add(healthItem(null, "-", "平台", "SYSTEM", "HIGH",
                    "可用的高级管理员不足 2 名（当前 " + seniors + " 名）",
                    "双人复核与应急恢复都需要另一名高级管理员，请先新增并启用超级管理员"));
        }

        for (SysUser u : admins) {
            String role = u.getAdminRole() == null ? ADMIN_ROLE_NORMAL : u.getAdminRole();
            if (u.getPermissionExpireAt() != null && u.getPermissionExpireAt().isBefore(now)) {
                items.add(healthItem(u, role, "MEDIUM", "临时授权已到期", "确认是否需要续期，或收回该账号的后台权限"));
            }
            if (u.getLastLoginAt() == null || u.getLastLoginAt().isBefore(now.minusDays(90))) {
                items.add(healthItem(u, role, "MEDIUM", "超过 90 天未登录", "长期闲置的高权限账号建议停用或降权"));
            }
            if (u.getLockedUntil() != null && u.getLockedUntil().isAfter(now)) {
                items.add(healthItem(u, role, "MEDIUM", "账号处于失败锁定状态", "核实是否为撞库导致，必要时手动解锁"));
            }
            if (ADMIN_ROLE_NORMAL.equals(role)
                    && (u.getPermissionsJson() == null || u.getPermissionsJson().isBlank())) {
                items.add(healthItem(u, role, "MEDIUM", "未配置模块权限（孤儿账号）",
                        "补充授权或停用该账号，避免无人负责的后台入口"));
            }
        }
        return items;
    }

    private Map<String, Object> healthItem(SysUser u, String role, String level,
                                           String issue, String suggestion) {
        return healthItem(u.getId(), u.getUsername(),
                u.getNickname() == null ? u.getUsername() : u.getNickname(),
                role, level, issue, suggestion);
    }

    private Map<String, Object> healthItem(Long accountId, String username, String displayName,
                                           String role, String level, String issue, String suggestion) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("accountId", accountId);
        row.put("username", username);
        row.put("displayName", displayName);
        row.put("adminRole", role);
        row.put("level", level);
        row.put("issue", issue);
        row.put("suggestion", suggestion);
        return row;
    }

}
