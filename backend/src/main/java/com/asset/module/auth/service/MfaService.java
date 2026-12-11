package com.asset.module.auth.service;

import com.asset.common.crypto.CryptoService;
import com.asset.common.crypto.Totp;
import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.admin.service.AuditActions;
import com.asset.module.admin.service.AuditTarget;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.system.entity.SecurityPolicy;
import com.asset.module.system.service.SecurityPolicyService;
import com.asset.security.AdminPrincipal;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理员动态口令（TOTP）。
 *
 * <p>存储口径：
 * <ul>
 *   <li>密钥用 {@link CryptoService} AES-GCM 加密后存 {@code sys_user.mfa_secret}——和身份证号同一套密钥；</li>
 *   <li>{@code mfa_bound_at} 为空表示"生成过密钥但没验证通过"，这种状态**不能拿来校验**，
 *       否则任何人点一下"生成密钥"就等于完成了两步验证（形同虚设）；</li>
 *   <li>解绑必须再输一次有效口令（证明手机还在手上），不能只靠会话里的身份。</li>
 * </ul>
 *
 * <p>为什么强制要求绑定：策略里 {@code mfa_for_sensitive=true} 时，如果"没绑定就跳过校验"，
 * 那么这个开关对绝大多数账号永远不会生效——真正的失败闭合是**拒绝操作并提示去绑定**。
 */
@Service
public class MfaService {

    private static final Logger log = LoggerFactory.getLogger(MfaService.class);

    private final SysUserMapper userMapper;
    private final CryptoService cryptoService;
    private final SecurityPolicyService policyService;
    private final MfaRecoveryService recoveryService;
    private final TrustedDeviceService trustedDevices;
    private final AdminOperationLogger operationLogger;
    private final String issuer;

    public MfaService(SysUserMapper userMapper,
                      CryptoService cryptoService,
                      SecurityPolicyService policyService,
                      MfaRecoveryService recoveryService,
                      TrustedDeviceService trustedDevices,
                      AdminOperationLogger operationLogger,
                      @Value("${app.mfa.issuer:资产处置平台}") String issuer) {
        this.userMapper = userMapper;
        this.cryptoService = cryptoService;
        this.policyService = policyService;
        this.recoveryService = recoveryService;
        this.trustedDevices = trustedDevices;
        this.operationLogger = operationLogger;
        this.issuer = issuer;
    }

    /** 当前账号的动态口令状态（给后台"我的安全"展示） */
    public Map<String, Object> status(AdminPrincipal actor) {
        SysUser user = require(actor);
        SecurityPolicy policy = policyService.load();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("bound", user.getMfaBoundAt() != null && user.getMfaSecret() != null);
        data.put("boundAt", user.getMfaBoundAt());
        data.put("required", policy.getMfaForSensitive() != null && policy.getMfaForSensitive() == 1);
        data.put("issuer", issuer);
        // 剩余恢复码数量：给页面提示"还剩几个，用完了要重新生成"
        data.put("recoveryRemaining", recoveryService.remaining(user.getId()));
        data.put("recoveryFormat", MfaRecoveryService.formatHint());
        // 信任设备：策略里的天数 + 当前已信任台数，页面据此决定是否显示该区块
        int trustDays = policy.getTrustedDeviceDays() == null ? 0 : policy.getTrustedDeviceDays();
        data.put("trustedDeviceDays", trustDays);
        data.put("trustedDeviceCount", trustDays > 0 ? trustedDevices.count(user.getId()) : 0);
        return data;
    }

    /**
     * 生成（或重置）密钥，返回 otpauth URI。
     *
     * <p>**此时还没有绑定**：必须再调 {@link #bind} 输入一次验证码，证明客户端已经正确录入。
     */
    @Transactional
    public Map<String, Object> startBind(AdminPrincipal actor) {
        SysUser user = require(actor);
        String secret = Totp.generateSecret();
        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, user.getId())
                .set(SysUser::getMfaSecret, cryptoService.encrypt(secret))
                .set(SysUser::getMfaBoundAt, null));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("secret", secret);
        data.put("otpauthUri", Totp.otpauthUri(issuer, user.getUsername(), secret));
        data.put("digits", 6);
        data.put("period", 30);
        return data;
    }

    /**
     * 完成绑定：用刚生成的密钥校验一次验证码，并**同时签发一批备用恢复码**。
     *
     * <p>恢复码放在绑定成功这一刻给出，是因为只有这时用户正处于"我正在配置"
     * 的心态，会认真保存；等到第一次要用才发现没有，就已经晚了。
     *
     * @return 明文恢复码（仅此一次），调用方必须原样展示给用户
     */
    @Transactional
    public List<String> bind(AdminPrincipal actor, String code) {
        SysUser user = require(actor);
        if (user.getMfaSecret() == null || user.getMfaSecret().isBlank()) {
            throw BusinessException.badRequest("请先生成动态口令密钥");
        }
        if (!Totp.verify(cryptoService.decrypt(user.getMfaSecret()), code)) {
            throw BusinessException.badRequest("动态口令不正确，请确认手机时间是否准确后重试");
        }
        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, user.getId())
                .set(SysUser::getMfaBoundAt, LocalDateTime.now()));
        List<String> codes = recoveryService.regenerate(user.getId());
        log.info("管理员 {} 完成 TOTP 绑定，签发 {} 个恢复码", user.getUsername(), codes.size());
        operationLogger.entry(actor, "管理员", AuditActions.MFA_BIND)
                .target(AuditTarget.ADMIN, user.getUsername())
                .detail("绑定动态口令，同时签发 " + codes.size() + " 个一次性备用恢复码")
                .diff("未绑定", "已绑定")
                .write();
        return codes;
    }

    /**
     * 重新生成恢复码（需要证明设备/口令仍在手上）。
     *
     * <p>为什么不用"仅靠登录态"：会话被盗时，攻击者最想做的就是刷一批恢复码留着用。
     */
    @Transactional
    public List<String> regenerateRecovery(AdminPrincipal actor, String code) {
        SysUser user = require(actor);
        if (user.getMfaBoundAt() == null || user.getMfaSecret() == null) {
            throw BusinessException.badRequest("请先绑定动态口令，再生成备用恢复码");
        }
        if (!passesSecondFactor(actor, user, code)) {
            throw BusinessException.badRequest("动态口令或恢复码不正确");
        }
        List<String> codes = recoveryService.regenerate(user.getId());
        operationLogger.log(actor, "管理员", "MFA_RECOVERY_REGENERATE", "管理员",
                "管理员 @" + user.getUsername(), "重新生成动态口令恢复码",
                "新签发 " + codes.size() + " 个一次性恢复码",
                "旧恢复码（如已生成）", "旧码作废 / 新码 " + codes.size() + " 个");
        return codes;
    }

    /** 解绑：必须再输一次有效口令（证明设备还在手上） */
    @Transactional
    public void unbind(AdminPrincipal actor, String code) {
        SysUser user = require(actor);
        if (user.getMfaBoundAt() == null) {
            throw BusinessException.badRequest("当前账号尚未绑定动态口令");
        }
        if (!Totp.verify(cryptoService.decrypt(user.getMfaSecret()), code)) {
            throw BusinessException.badRequest("动态口令不正确");
        }
        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, user.getId())
                .set(SysUser::getMfaSecret, null)
                .set(SysUser::getMfaBoundAt, null));
        // 解绑后恢复码必须一起清掉：它们是"绕过 TOTP"的旁路，留着等于绑定白解
        recoveryService.clear(user.getId());
        // 信任设备的令牌同样是一条旁路，解绑必须一并作废，否则解绑等于没解
        int revoked = trustedDevices.revokeAll(user.getId(), "解绑动态口令");
        log.info("管理员 {} 解绑 TOTP（恢复码已清除）", user.getUsername());
        operationLogger.entry(actor, "管理员", AuditActions.MFA_UNBIND)
                .target(AuditTarget.ADMIN, user.getUsername())
                .detail("解绑动态口令，备用恢复码一并清除"
                        + (revoked > 0 ? "，撤销 " + revoked + " 台信任设备" : ""))
                .diff("已绑定", "未绑定")
                .write();
    }

    /** 当前账号的信任设备列表 */
    public List<Map<String, Object>> trustedDeviceList(AdminPrincipal actor) {
        SysUser user = require(actor);
        return trustedDevices.list(user.getId());
    }

    /**
     * 信任当前设备：必须先用口令（或恢复码）证明手机还在手上。
     *
     * <p>不提供"仅凭登录态就能开通免密"的路径——会话被盗时，那等于让攻击者自助延长寿命。
     */
    @Transactional
    public Map<String, Object> trustCurrentDevice(AdminPrincipal actor, String code, Integer requestedDays, String label) {
        SysUser user = require(actor);
        if (user.getMfaBoundAt() == null || user.getMfaSecret() == null) {
            throw BusinessException.badRequest("请先绑定动态口令，再信任当前设备");
        }
        SecurityPolicy policy = policyService.load();
        int days = policy.getTrustedDeviceDays() == null ? 0 : policy.getTrustedDeviceDays();
        if (days <= 0) {
            throw BusinessException.badRequest("当前安全策略未开启「信任设备」，请联系系统管理员");
        }
        if (code == null || code.isBlank() || !passesSecondFactor(actor, user, code)) {
            throw BusinessException.badRequest("动态口令或恢复码不正确，无法信任本设备");
        }
        // 用户可选 7 / 14 / 30，但不能超过策略上限：上限是管理员给这台平台定的底线
        int chosen = requestedDays == null ? days : requestedDays;
        if (chosen < 1) throw BusinessException.badRequest("信任天数至少 1 天");
        if (chosen > days) {
            throw BusinessException.badRequest("当前策略允许最长 " + days + " 天，请重新选择");
        }
        Map<String, Object> issued = trustedDevices.issue(user.getId(), chosen, label,
                actor == null ? null : actor.ip(), actor == null ? null : actor.userAgent());
        operationLogger.entry(actor, "管理员", AuditActions.MFA_TRUST_DEVICE)
                .target(AuditTarget.ADMIN, "管理员 @" + user.getUsername())
                .detail("信任当前设备 " + chosen + " 天，期间敏感操作免输动态口令")
                .diff("未信任设备", "已信任（" + issued.get("expiresAt") + " 到期）")
                .write();
        return issued;
    }

    /** 撤销一台信任设备（只能撤自己的） */
    @Transactional
    public void revokeTrustedDevice(AdminPrincipal actor, Long id) {
        SysUser user = require(actor);
        if (!trustedDevices.revoke(user.getId(), id, "手动撤销")) {
            throw BusinessException.badRequest("设备不存在或已撤销");
        }
        operationLogger.entry(actor, "管理员", AuditActions.MFA_TRUST_REVOKE)
                .target(AuditTarget.ADMIN, "管理员 @" + user.getUsername())
                .detail("撤销一台信任设备，该设备下次敏感操作需重新验证")
                .diff("已信任", "已撤销")
                .write();
    }

    /** 撤销全部信任设备 */
    @Transactional
    public int revokeAllTrustedDevices(AdminPrincipal actor) {
        SysUser user = require(actor);
        int n = trustedDevices.revokeAll(user.getId(), "手动全部撤销");
        if (n > 0) {
            operationLogger.entry(actor, "管理员", AuditActions.MFA_TRUST_REVOKE)
                    .target(AuditTarget.ADMIN, "管理员 @" + user.getUsername())
                    .detail("撤销全部信任设备（" + n + " 台）")
                    .diff("已信任 " + n + " 台", "已撤销")
                    .write();
        }
        return n;
    }

    /**
     * 敏感操作前校验（由业务入口调用）。
     *
     * <p>策略关闭时直接放行；策略开启但账号未绑定时**拒绝并提示去绑定**——
     * 不能"没绑就跳过"，那等于把开关变成摆设。
     */
    public void verifySensitive(AdminPrincipal actor, String code) {
        SecurityPolicy policy = policyService.load();
        boolean required = policy.getMfaForSensitive() != null && policy.getMfaForSensitive() == 1;
        if (!required) return;
        SysUser user = require(actor);
        if (user.getMfaBoundAt() == null || user.getMfaSecret() == null) {
            throw BusinessException.forbidden(
                    "该操作为敏感操作，需先绑定动态口令：系统管理 → 管理员 → 我的动态口令");
        }
        // 信任设备：同一台浏览器在有效期内免重复输码（令牌由请求头带上来，业务入口不用感知）
        if (trustedDevices.verifyFromCurrentRequest(user.getId())) {
            log.debug("管理员 {} 使用信任设备通过二次验证", user.getUsername());
            return;
        }
        if (code == null || code.isBlank()) {
            throw BusinessException.badRequest("请输入 6 位动态口令，或一个备用恢复码");
        }
        if (passesSecondFactor(actor, user, code)) return;
        throw BusinessException.badRequest("动态口令或恢复码不正确");
    }

    /**
     * 第二因素校验：6 位数字走 TOTP，其它格式按**一次性恢复码**处理。
     *
     * <p>为什么把两种输入合到一个参数：敏感操作弹窗只有一个输入框，让用户在
     * "我该填口令还是恢复码"之间做选择，等于逼人在紧急时刻回忆规则。
     * 按格式分流是确定的：TOTP 恒为 6 位数字，恢复码是 `XXXX-XXXX`。
     *
     * <p>恢复码一旦命中就立即作废并写审计（`MFA_RECOVERY_USED`）——
     * 它是"手机不在身边"时的旁路，用掉必须留痕，剩余数量也要能看出来。
     */
    private boolean passesSecondFactor(AdminPrincipal actor, SysUser user, String code) {
        String input = code == null ? "" : code.trim();
        if (MfaRecoveryService.looksLikeTotp(input)) {
            return Totp.verify(cryptoService.decrypt(user.getMfaSecret()), input);
        }
        // 审计要带来源 IP：优先用调用方主体，缺失时退回一个只含账号信息的壳
        AdminPrincipal who = actor != null ? actor : new AdminPrincipal(
                user.getId(), user.getUsername(), user.getAdminRole(),
                Set.of(), null, false, null, null, user.getUserType());
        boolean ok = recoveryService.consume(user.getId(), input, who.ip());
        if (ok) {
            log.warn("管理员 {} 使用备用恢复码通过二次验证（剩余 {} 个）",
                    user.getUsername(), recoveryService.remaining(user.getId()));
            long remaining = recoveryService.remaining(user.getId());
            operationLogger.entry(who, "管理员", "MFA_RECOVERY_USED")
                    .target(AuditTarget.ADMIN, "管理员 @" + user.getUsername())
                    .detail("使用一次性备用恢复码通过二次验证（剩余 " + remaining + " 个）")
                    .diff("恢复码未使用", "恢复码已作废（剩余 " + remaining + " 个）")
                    .write();
        }
        return ok;
    }

    private SysUser require(AdminPrincipal actor) {
        SysUser user = actor == null || actor.accountId() == null
                ? null : userMapper.selectById(actor.accountId());
        if (user == null) throw BusinessException.unauthorized("登录状态已失效，请重新登录");
        return user;
    }
}
