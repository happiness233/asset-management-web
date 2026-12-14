package com.asset.module.auth.service;

import com.asset.common.exception.BusinessException;
import com.asset.common.util.PasswordRules;
import com.asset.module.auth.captcha.CaptchaService;
import com.asset.module.auth.dto.AvailableVO;
import com.asset.module.auth.dto.CaptchaVO;
import com.asset.module.auth.dto.LoginResponse;
import com.asset.module.auth.dto.RegisterRequest;
import com.asset.module.auth.dto.UserVO;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.feature.service.FeatureCatalog;
import com.asset.module.feature.service.FeatureSwitchService;
import com.asset.module.invite.entity.InviteCode;
import com.asset.module.invite.mapper.InviteCodeMapper;
import com.asset.module.message.entity.SysMessage;
import com.asset.module.message.mapper.SysMessageMapper;
import com.asset.module.session.service.AdminSessionService;
import com.asset.module.sms.entity.SmsCode;
import com.asset.module.sms.service.SmsCodeService;
import com.asset.module.system.entity.SecurityPolicy;
import com.asset.module.system.mapper.SecurityPolicyMapper;
import com.asset.security.AdminPermission;
import com.asset.security.AdminPrincipal;
import com.asset.security.SessionGuard;
import com.asset.security.JwtTokenProvider;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 登录与会话（切片 1 最小闭环）。
 *
 * <p>三条必须守住的规则：
 * <ol>
 *   <li><b>身份只来自数据库</b>：不接受任何请求体里的角色/权限；</li>
 *   <li><b>防账号枚举</b>：账号不存在与密码错误返回**同一句文案**，
 *       且账号不存在时也跑一次 BCrypt 比对，避免用响应耗时探测账号是否存在；</li>
 *   <li><b>锁定落在库上</b>：失败次数与锁定截止时间写 {@code sys_user}，
 *       绝不只存前端；锁定期间即使密码正确也拒绝。</li>
 * </ol>
 *
 * <p>与文档的一处有意差异：密码校验**通过之后**才提示「已封禁 / 已注销」。
 * 这既不影响防枚举（不知道密码的人看不到这句话），又能让被封禁的用户知道该找客服，
 * 比统一提示"用户名或密码错误"更可用。
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    /** 对外统一文案：不可区分"账号不存在"与"密码错误" */
    private static final String CREDENTIAL_ERROR = "用户名或密码错误";
    private static final String SESSION_ERROR = "登录状态已失效，请重新登录";

    private static final int DEFAULT_MAX_FAILED = 5;
    private static final int DEFAULT_LOCK_MINUTES = 10;

    private final SysUserMapper userMapper;
    private final SecurityPolicyMapper policyMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider tokenProvider;
    private final ObjectMapper objectMapper;
    private final CaptchaService captchaService;
    private final InviteCodeMapper inviteCodeMapper;
    private final SysMessageMapper messageMapper;
    private final LoginLogService loginLogService;
    private final LoginThrottleService loginThrottle;
    private final SessionGuard sessionGuard;
    private final AdminSessionService adminSessionService;
    private final SmsCodeService smsCodeService;
    private final FeatureSwitchService featureSwitch;

    /**
     * 用于"账号不存在"时也消耗一次 BCrypt 比对时间。
     * 由编码器在构造时生成，避免硬编码哈希与当前强度不一致。
     */
    private final String timingDummyHash;

    public AuthService(SysUserMapper userMapper,
                       SecurityPolicyMapper policyMapper,
                       PasswordEncoder passwordEncoder,
                       JwtTokenProvider tokenProvider,
                       ObjectMapper objectMapper,
                       CaptchaService captchaService,
                       InviteCodeMapper inviteCodeMapper,
                       SysMessageMapper messageMapper,
                       LoginLogService loginLogService,
                       LoginThrottleService loginThrottle,
                       SessionGuard sessionGuard,
                       AdminSessionService adminSessionService,
                       SmsCodeService smsCodeService,
                       FeatureSwitchService featureSwitch) {
        this.userMapper = userMapper;
        this.policyMapper = policyMapper;
        this.passwordEncoder = passwordEncoder;
        this.tokenProvider = tokenProvider;
        this.objectMapper = objectMapper;
        this.captchaService = captchaService;
        this.inviteCodeMapper = inviteCodeMapper;
        this.messageMapper = messageMapper;
        this.loginLogService = loginLogService;
        this.loginThrottle = loginThrottle;
        this.sessionGuard = sessionGuard;
        this.adminSessionService = adminSessionService;
        this.smsCodeService = smsCodeService;
        this.featureSwitch = featureSwitch;
        this.timingDummyHash = passwordEncoder.encode("timing-equalizer-not-a-real-password");
    }

    // ------------------------------------------------------------------
    //  登录
    // ------------------------------------------------------------------

    @Transactional
    public LoginResponse login(String rawUsername, String rawPassword, String ip, String userAgent) {
        String username = rawUsername == null ? "" : rawUsername.trim();

        // IP 维度限流放在最前面：不存在的用户名也要计入，否则撞库只要换用户名就能绕过账号锁定
        SecurityPolicy policy = loadPolicy();
        assertIpNotThrottled(ip, policy);

        SysUser user = userMapper.selectByUsernameIncludingDeleted(username);

        if (user == null) {
            // 消耗与真实比对相当的 CPU 时间，避免靠响应耗时判断账号是否存在
            passwordEncoder.matches(rawPassword, timingDummyHash);
            loginLogService.record(null, username, ip, userAgent, false, "BAD_CREDENTIALS");
            throw BusinessException.unauthorized(CREDENTIAL_ERROR);
        }

        assertNotLocked(user);

        if (!passwordEncoder.matches(rawPassword, user.getPassword())) {
            registerFailure(user, policy);
            loginLogService.record(user.getId(), username, ip, userAgent, false, "BAD_CREDENTIALS");
            throw BusinessException.unauthorized(CREDENTIAL_ERROR);
        }

        // 登录开关停用：普通账号拒绝，SYSTEM 管理员仍可登录进后台改开关（避免锁死）。
        // 放在密码校验之后——密码错了仍返回统一凭据错误，不泄露开关状态。
        // 匿名应急恢复通道 /auth/recover-system 不走这里，始终可用。
        if (featureSwitch.blocks("SITE_LOGIN", "POST")
                && !"SYSTEM".equals(user.getAdminRole())) {
            loginLogService.record(user.getId(), username, ip, userAgent, false, "LOCKED");
            throw new BusinessException(423, "登录暂不开放，请稍后再试；系统管理员仍可登录");
        }

        // 密码已对，此处可以给出准确原因（不影响防枚举）
        if (user.getDeleted() != null && user.getDeleted() == 1) {
            loginLogService.record(user.getId(), username, ip, userAgent, false, "DISABLED");
            throw BusinessException.unauthorized("该账号已注销，如需恢复请联系平台客服");
        }
        if (user.getStatus() != null && user.getStatus() == 0) {
            loginLogService.record(user.getId(), username, ip, userAgent, false, "DISABLED");
            throw BusinessException.forbidden(disabledMessage(user));
        }

        loginLogService.record(user.getId(), username, ip, userAgent, true, null);
        touchLogin(user, ip, userAgent);
        // 清掉该账号遗留的空闲计时：SessionGuard 的 idle 记录按账号共享、
        // 且"非首次见到"才判超时。若不清，旧时间戳会让刚登录成功的第一个请求
        // （fetchSecurityPolicy / /me）被判空闲超时 → 401 → 前端硬跳登录页，
        // 表现为"一键体验偶尔失败、刷新一下再点就好了"。新登录即代表活跃。
        sessionGuard.forget(user.getId());

        String token = tokenProvider.createToken(
                user.getId(), user.getUsername(), user.getRole(), user.getAdminRole(),
                user.getTokenVersion());
        // 服务端会话台账：管理员登录建档，之后才能「查看在线设备 / 踢掉某一个」
        adminSessionService.open(user, token, ip, userAgent);
        return new LoginResponse(token, toUserVO(user));
    }

    // ------------------------------------------------------------------
    //  当前用户 / 会话主体
    // ------------------------------------------------------------------

    /** {@code GET /api/auth/me}：按 token 里的账号 ID 取**最新**资料 */
    public UserVO me(Long accountId) {
        SysUser user = accountId == null ? null : userMapper.selectById(accountId);
        if (user == null) {
            throw BusinessException.unauthorized(SESSION_ERROR);
        }
        if (user.getStatus() != null && user.getStatus() == 0) {
            throw BusinessException.forbidden(disabledMessage(user));
        }
        return toUserVO(user);
    }

    /**
     * 「账号已停用」的提示文案。
     *
     * <p>管理员是被「停用」，普通用户是被「封禁」——两者处理入口完全不同
     * （管理员找系统管理员，用户走申诉）。用同一句"已被封禁：违反平台规则"
     * 会让被停用的运营管理员以为自己违规了。
     */
    private String disabledMessage(SysUser user) {
        if ("ADMIN".equals(user.getRole())) {
            return "该管理员账号已停用，请联系系统管理员";
        }
        String reason = user.getBanReason() == null || user.getBanReason().isBlank()
                ? "违反平台规则" : user.getBanReason();
        return "账号已被封禁：" + reason + "，如有疑问请联系客服";
    }

    /**
     * 由 JWT 过滤器调用：把账号转成服务端主体（ThreadLocal）。
     *
     * <p>权限一律**现查库**，不读 token 里的声明——否则后台收回权限后，
     * 用户拿着旧 token 依然能操作，直到 token 过期。
     */
    public AdminPrincipal buildPrincipal(SysUser user, String ip, String userAgent) {
        return new AdminPrincipal(
                user.getId(),
                user.getUsername(),
                user.getAdminRole(),
                parsePermissions(user),
                user.getPermissionExpireAt(),
                user.getReadOnly() != null && user.getReadOnly() == 1,
                ip,
                userAgent,
                user.getUserType()
        );
    }

    /**
     * 登录 / 刷新资料时下发的账号视图。
     *
     * <p>权限取 {@link AdminPrincipal#effectivePermissions()} 的**生效值**：
     * 与每次请求时服务端裁决用的是同一份数据（现查库 + 过期回收），
     * 不会出现「页面显示有权限、点下去 403」或反过来。
     */
    public UserVO toUserVO(SysUser u) {
        SecurityPolicy policy = loadPolicy();
        LocalDateTime passwordExpireAt = sessionGuard.passwordExpireAt(u, policy);
        boolean passwordExpired = passwordExpireAt != null
                && LocalDateTime.now().isAfter(passwordExpireAt);

        if (!"ADMIN".equals(u.getRole())) {
            return UserVO.from(u).withPassword(passwordExpireAt, passwordExpired);
        }
        AdminPrincipal p = buildPrincipal(u, null, null);
        List<String> permissions = p.effectivePermissions().stream().map(Enum::name).toList();
        return UserVO.from(u, permissions, p.readOnly(), parseStringList(u.getScopeRegions()),
                u.getPermissionExpireAt(), p.permissionExpired())
                .withPassword(passwordExpireAt, passwordExpired);
    }

    private List<String> parseStringList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() { });
        } catch (Exception e) {
            log.warn("账号 {} 的 scope_regions 解析失败，按全部区域处理", json);
            return List.of();
        }
    }

    public SysUser findById(Long accountId) {
        return accountId == null ? null : userMapper.selectById(accountId);
    }

    // ------------------------------------------------------------------
    //  图形验证码
    // ------------------------------------------------------------------

    /** {@code GET /api/auth/captcha}：生成一张新验证码，答案只留在服务端 */
    public CaptchaVO issueCaptcha() {
        CaptchaService.Issued issued = captchaService.issue();
        return new CaptchaVO(issued.id(), issued.image(), issued.expireSeconds());
    }

    /**
     * {@code POST /api/auth/captcha/verify}：只校验、不销毁（前端失焦即时提示用）。
     *
     * @return {@code null} 表示通过；否则是给用户看的原因
     */
    public String checkCaptcha(String id, String code) {
        return captchaService.check(id, code);
    }

    // ------------------------------------------------------------------
    //  注册前置校验（用户名 / 手机号 / 邀请码）
    // ------------------------------------------------------------------

    /**
     * 用户名是否可用。
     *
     * <p>必须查「包含已注销」：{@code uk_username} 是物理唯一索引，
     * 注销账号仍占着这个名字，若这里说「可用」而插入时报唯一键冲突，用户会看到无法理解的报错。
     */
    public AvailableVO usernameAvailable(String username) {
        String value = username == null ? "" : username.trim();
        if (!value.matches("^[A-Za-z][A-Za-z0-9_]{3,19}$")) {
            return AvailableVO.of(false, "用户名需 4-20 位，字母开头，可含数字与下划线");
        }
        boolean taken = userMapper.selectByUsernameIncludingDeleted(value) != null;
        return AvailableVO.of(!taken, taken ? "该用户名已被注册" : "");
    }

    public AvailableVO phoneAvailable(String phone) {
        String value = phone == null ? "" : phone.trim();
        if (!value.matches("^1[3-9]\\d{9}$")) {
            return AvailableVO.of(false, "手机号格式不正确");
        }
        boolean taken = userMapper.selectByPhone(value) != null;
        return AvailableVO.of(!taken, taken ? "该手机号已注册" : "");
    }

    /**
     * 邀请码是否可用（企业注册页失焦校验）。
     *
     * <p>只做预检，不占用；真正的占用在 {@link #register} 里用条件更新完成，
     * 防止两个请求同时通过预检后都注册成功。
     */
    public AvailableVO inviteCodeAvailable(String code) {
        String value = code == null ? "" : code.trim().toUpperCase();
        if (value.isEmpty()) return AvailableVO.of(false, "企业注册需要平台邀请码");
        InviteCode record = inviteCodeMapper.selectOne(
                Wrappers.<InviteCode>lambdaQuery().eq(InviteCode::getCode, value));
        if (record == null) return AvailableVO.of(false, "企业邀请码无效");
        if (InviteCode.DISABLED.equals(record.getStatus())) return AvailableVO.of(false, "该邀请码已作废");
        if (InviteCode.USED.equals(record.getStatus())) return AvailableVO.of(false, "该邀请码已被使用");
        if (record.getExpireAt() != null && record.getExpireAt().isBefore(LocalDateTime.now())) {
            return AvailableVO.of(false, "该邀请码已过期");
        }
        return AvailableVO.of(true, "邀请码有效");
    }

    // ------------------------------------------------------------------
    //  注册
    // ------------------------------------------------------------------

    /**
     * 注册并直接登录（返回 token，前端注册成功即进入登录态）。
     *
     * <p>顺序刻意如此：
     * <ol>
     *   <li>密码规则；</li>
     *   <li><b>图形验证码</b>——放在账号存在性判断之前，否则注册接口就成了
     *       一个免验证码的「用户名/手机号是否已注册」探测工具；</li>
     *   <li>用户名 / 手机号唯一；</li>
     *   <li>邀请码（仅企业）；</li>
     *   <li>写库 + 占用邀请码 + 销毁验证码。</li>
     * </ol>
     *
     * <p>企业注册**只创建账号**（{@code enterprise_status = NONE}）：
     * 信用代码与资质材料在「认证中心」提交，审核通过后才具备发布权限。
     * 注册阶段就把状态置为 PENDING 会让用户在认证中心永远只看到"审核中"、无表单可填。
     */
    @Transactional
    public LoginResponse register(RegisterRequest req) {
        String userType = req.userType() == null ? "" : req.userType().trim().toUpperCase();
        boolean enterprise = "ENTERPRISE".equals(userType);
        if (!enterprise && !"PERSONAL".equals(userType)) {
            throw BusinessException.badRequest("账号类型不正确");
        }

        // 注册开关（只停注册、不停登录）：个人与企业各自独立，可只停一类。
        // 放在请求体校验之前，维护期不泄露用户名/手机号是否已被占用。
        // 登录不设开关——它是系统生命线，关掉且管理员会话过期就再也进不来改。
        String regCode = enterprise ? "REGISTER_ENTERPRISE" : "REGISTER_PERSONAL";
        if (featureSwitch.blocks(regCode, "POST")) {
            String name = FeatureCatalog.find(regCode).map(FeatureCatalog.Def::name).orElse(regCode);
            throw new BusinessException(423, name + "暂未开放，请稍后再试；已有账号可正常登录");
        }

        String username = req.username().trim();
        String phone = req.phone().trim();
        // 注册密码规则与改密/重置统一走 PasswordRules（策略事实源）：
        // 读 sys_security_policy 的最小长度与复杂度要求 + 禁弱口令
        SecurityPolicy policy = loadPolicy();
        PasswordRules.assertStrong(
                req.password(),
                policy == null ? null : policy.getPasswordMinLength(),
                policy == null || policy.getRequireComplexity() == null
                        ? null : policy.getRequireComplexity() == 1);

        String captchaError = captchaService.check(req.captchaId(), req.captchaCode());
        if (captchaError != null) {
            throw BusinessException.badRequest(captchaError);
        }

        if (userMapper.selectByUsernameIncludingDeleted(username) != null) {
            throw BusinessException.badRequest("该用户名已被注册");
        }
        if (userMapper.selectByPhone(phone) != null) {
            throw BusinessException.badRequest("该手机号已注册，请直接登录");
        }

        InviteCode invite = null;
        if (enterprise) {
            String code = req.inviteCode() == null ? "" : req.inviteCode().trim().toUpperCase();
            if (code.isEmpty()) {
                throw BusinessException.badRequest("企业注册需要平台邀请码");
            }
            invite = inviteCodeMapper.selectOne(
                    Wrappers.<InviteCode>lambdaQuery().eq(InviteCode::getCode, code));
            AvailableVO check = inviteCodeAvailable(code);
            if (!check.available()) {
                throw BusinessException.badRequest(check.message());
            }
        }

        // 短信通道一旦接入，注册升级为「图形码 + 短信码」双校验。
        // 必须由服务端 consume：前端能跳过的校验等于没有校验。
        // 通道关闭时整段跳过，行为与接入前完全一致（不会让注册突然不可用）。
        if (smsCodeService.channel().configured()
                && !smsCodeService.consume(phone, SmsCode.REGISTER, req.smsCode())) {
            throw BusinessException.badRequest("短信验证码不正确或已失效，请重新获取");
        }

        SysUser user = new SysUser();
        user.setUsername(username);        user.setPassword(passwordEncoder.encode(req.password()));
        user.setPhone(phone);
        user.setRole(enterprise ? "ENTERPRISE" : "USER");
        user.setUserType(enterprise ? "ENTERPRISE" : "PERSONAL");
        user.setNickname(firstNonBlank(
                enterprise ? req.company() : req.nickname(),
                enterprise ? null : req.realName(),
                username));
        if (!enterprise) {
            user.setRealName(blankToNull(req.realName()));
        } else {
            user.setCompany(blankToNull(req.company()));
            user.setContactTitle(blankToNull(req.contactTitle()));
            user.setInviteCode(invite.getCode());
        }
        // 注册阶段不做任何认证：实名与企业资质都在「认证中心」提交
        user.setEnterpriseStatus("NONE");
        user.setIdentityStatus("NONE");
        user.setStatus(1);
        user.setDeleted(0);
        user.setReadOnly(0);
        user.setMfaEnabled(1);
        user.setFailedAttempts(0);
        userMapper.insert(user);

        if (enterprise) {
            // 条件更新：并发下只有一个请求能把 UNUSED 改成 USED，其余拿到 0 行
            int rows = inviteCodeMapper.update(null, Wrappers.<InviteCode>lambdaUpdate()
                    .eq(InviteCode::getId, invite.getId())
                    .eq(InviteCode::getStatus, InviteCode.UNUSED)
                    .set(InviteCode::getStatus, InviteCode.USED)
                    .set(InviteCode::getUsedBy, user.getId())
                    .set(InviteCode::getUsedAt, LocalDateTime.now()));
            if (rows == 0) {
                // 抛异常让事务回滚，避免「账号建了但邀请码没占上」
                throw BusinessException.badRequest("该邀请码已被使用");
            }
        }

        // 一次性验证码：提交成功即销毁（失败不销毁，便于用户修正后重提）
        captchaService.consume(req.captchaId(), req.captchaCode());

        pushWelcomeMessage(user, enterprise);

        String token = tokenProvider.createToken(
                user.getId(), user.getUsername(), user.getRole(), user.getAdminRole(),
                user.getTokenVersion());
        return new LoginResponse(token, toUserVO(user));
    }

    /**
     * 注册欢迎消息（走前台消息域 {@code sys_message}）。
     *
     * <p>企业提示去提交资质、个人提示去做实名，而不是泛泛的"欢迎加入"——
     * 用户下一步该做什么必须写清楚，否则注册完就停在首页不知道往哪走。
     */
    private void pushWelcomeMessage(SysUser user, boolean enterprise) {
        SysMessage message = new SysMessage();
        message.setUserId(user.getId());
        message.setMsgType(enterprise ? SysMessage.TYPE_ENTERPRISE : SysMessage.TYPE_SYSTEM);
        message.setTitle("欢迎加入资产处置平台");
        message.setContent(enterprise
                ? "你的企业账号已创建。请前往「认证中心」提交企业资质（统一社会信用代码、营业执照、授权委托书），审核通过后即可发布资产。"
                : "账号已创建。建议前往「认证中心」完成实名认证，以便更顺利地进行意向对接与法拍报名。");
        message.setLink("/my/certification");
        message.setIsRead(0);
        messageMapper.insert(message);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value.trim();
        }
        return null;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    private SecurityPolicy loadPolicy() {
        SecurityPolicy policy = policyMapper.selectById(1L);
        if (policy == null) {
            policy = new SecurityPolicy();
            policy.setMaxFailedAttempts(DEFAULT_MAX_FAILED);
            policy.setLockMinutes(DEFAULT_LOCK_MINUTES);
        }
        return policy;
    }

    private void assertNotLocked(SysUser user) {
        LocalDateTime until = user.getLockedUntil();
        if (until == null || !until.isAfter(LocalDateTime.now())) return;
        // 向上取整到分钟，避免提示"请 0 分钟后再试"
        long minutes = Math.max(1, (Duration.between(LocalDateTime.now(), until).getSeconds() + 59) / 60);
        throw BusinessException.unauthorized("账号已被临时锁定，请 " + minutes + " 分钟后再试");
    }

    /**
     * 单 IP 失败次数超阈值 → 429。
     *
     * <p>用 429 而不是 401/403：401 会让前端清登录态（用户此时本来就没登录，清空无意义），
     * 403 语义是"没权限"，而这里只是"太频繁，等一会儿"。
     */
    private void assertIpNotThrottled(String ip, SecurityPolicy policy) {
        int window = policy.getLockMinutes() == null ? DEFAULT_LOCK_MINUTES : policy.getLockMinutes();
        int limit = loginThrottle.ipLimit(
                policy.getMaxFailedAttempts() == null ? DEFAULT_MAX_FAILED : policy.getMaxFailedAttempts());
        int failures = loginThrottle.failuresOfIp(ip, window);
        if (failures < limit) return;
        long minutes = loginThrottle.minutesUntilRetry(ip, window);
        log.warn("IP {} 在 {} 分钟内登录失败 {} 次（上限 {}），已限流", ip, window, failures, limit);
        throw BusinessException.tooManyRequests(
                "同一网络登录失败次数过多，请 " + minutes + " 分钟后再试");
    }

    private void registerFailure(SysUser user, SecurityPolicy policy) {
        int max = policy.getMaxFailedAttempts() == null ? DEFAULT_MAX_FAILED : policy.getMaxFailedAttempts();
        int lockMinutes = policy.getLockMinutes() == null ? DEFAULT_LOCK_MINUTES : policy.getLockMinutes();

        int attempts = (user.getFailedAttempts() == null ? 0 : user.getFailedAttempts()) + 1;
        SysUser patch = new SysUser();
        patch.setId(user.getId());
        if (attempts >= max) {
            patch.setFailedAttempts(0);
            patch.setLockedUntil(LocalDateTime.now().plusMinutes(lockMinutes));
            log.warn("账号 {} 连续登录失败 {} 次，锁定 {} 分钟", user.getUsername(), max, lockMinutes);
        } else {
            patch.setFailedAttempts(attempts);
        }
        userMapper.updateById(patch);
    }

    private void touchLogin(SysUser user, String ip, String userAgent) {
        String ua = userAgent == null ? null
                : (userAgent.length() > 500 ? userAgent.substring(0, 500) : userAgent);
        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, user.getId())
                .set(SysUser::getLastLoginAt, LocalDateTime.now())
                .set(SysUser::getLastLoginIp, ip)
                .set(SysUser::getLastLoginUa, ua)
                .set(SysUser::getFailedAttempts, 0)
                .set(SysUser::getLockedUntil, null));
    }

    /**
     * 解析运营管理员的模块权限。
     * SYSTEM / SUPER 不需要这张表（前者受职责分离约束，后者天然全量）；
     * 未配置时按「除账号治理外的全部业务模块」兜底，与前端默认一致。
     */
    private Set<AdminPermission> parsePermissions(SysUser user) {
        if (!"ADMIN".equals(user.getRole())) return Set.of();
        if ("SYSTEM".equals(user.getAdminRole()) || "SUPER".equals(user.getAdminRole())) {
            return Set.of(AdminPermission.values());
        }
        if (user.getPermissionsJson() == null || user.getPermissionsJson().isBlank()) {
            return AdminPermission.defaultForAdmin();
        }
        try {
            List<String> names = objectMapper.readValue(
                    user.getPermissionsJson(), new TypeReference<List<String>>() { });
            Set<AdminPermission> set = new LinkedHashSet<>();
            for (String name : names) {
                try {
                    set.add(AdminPermission.valueOf(name));
                } catch (IllegalArgumentException ignored) {
                    log.warn("账号 {} 存在未知权限点 {}，已忽略", user.getUsername(), name);
                }
            }
            return set;
        } catch (Exception e) {
            log.warn("账号 {} 的 permissions_json 解析失败，按默认权限处理", user.getUsername());
            return AdminPermission.defaultForAdmin();
        }
    }
}
