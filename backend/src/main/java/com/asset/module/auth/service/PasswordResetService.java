package com.asset.module.auth.service;

import com.asset.common.api.PageData;
import com.asset.common.crypto.CryptoService;
import com.asset.common.exception.BusinessException;
import com.asset.common.util.PasswordRules;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.admin.service.AuditActions;
import com.asset.module.admin.service.AuditTarget;
import com.asset.module.auth.dto.PasswordResetDtos;
import com.asset.module.auth.entity.PasswordResetRequest;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.PasswordResetRequestMapper;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.sms.entity.SmsCode;
import com.asset.module.sms.service.SmsCodeService;
import com.asset.module.system.entity.SecurityPolicy;
import com.asset.module.system.service.SecurityPolicyService;
import com.asset.module.usercenter.service.MyMessageService;
import com.asset.security.AdminPrincipal;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;

/**
 * 密码找回（v5.98）。
 *
 * <p><b>为什么不做"验证码自助重置"</b>：本系统短信本期不接，也没有邮箱，
 * 任何"发码到手机"的方案都落不了地。所以走**人工核实 + 一次性重置码**：
 * <ol>
 *   <li>用户匿名提交「账号 + 注册手机号 + 证件后四位」；</li>
 *   <li>后台核对（能看到实名资料、企业资质、注册手机号），必要时电话回拨；</li>
 *   <li>批准时生成 6 位重置码，<b>明文只返回这一次</b>，由客服电话/当面告知；</li>
 *   <li>用户凭「申请编号 + 手机后四位 + 重置码」自助设置新密码，10 分钟内有效、错 5 次作废。</li>
 * </ol>
 *
 * <p>三条安全约定：
 * <ul>
 *   <li><b>不探测账号</b>：申请接口无论信息是否匹配，返回同一个形状（编号 + 同一句提示）；</li>
 *   <li><b>重置码不落库</b>：只存 `sha256(request_no + ":" + code)`；</li>
 *   <li><b>重置成功后强制下线</b>：`token_version + 1` + 撤销信任设备，旧会话立即失效。</li>
 * </ul>
 */
@Service
public class PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter NO_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final SecureRandom RANDOM = new SecureRandom();

    /** 同账号 24 小时内最多 3 条待处理申请，防止刷单把后台淹掉 */
    private static final int MAX_APPLY_PER_DAY = 3;
    /** 重置码有效期：客服电话告知后，用户通常几分钟内就能操作完 */
    private static final int CODE_MINUTES = 10;
    private static final int MAX_ATTEMPTS = 5;

    private final PasswordResetRequestMapper mapper;
    private final SysUserMapper userMapper;
    private final SecurityPolicyService policyService;
    private final CryptoService cryptoService;
    private final PasswordEncoder passwordEncoder;
    private final TrustedDeviceService trustedDevices;
    private final MyMessageService messageService;
    private final AdminOperationLogger operationLogger;
    private final SmsCodeService smsCodeService;
    /**
     * 成功重置那一步要"改密码 + 改申请状态 + 撤销设备 + 写审计"同生共死；
     * 而"重置码错误计数"必须**立刻落库**——如果整段都在一个事务里，
     * 抛异常会把错误次数一起回滚，等于给了无限次尝试。
     */
    private final TransactionTemplate tx;

    public PasswordResetService(PasswordResetRequestMapper mapper,
                                SysUserMapper userMapper,
                                SecurityPolicyService policyService,
                                CryptoService cryptoService,
                                PasswordEncoder passwordEncoder,
                                TrustedDeviceService trustedDevices,
                                MyMessageService messageService,
                                AdminOperationLogger operationLogger,
                                SmsCodeService smsCodeService,
                                PlatformTransactionManager txManager) {
        this.mapper = mapper;
        this.userMapper = userMapper;
        this.policyService = policyService;
        this.cryptoService = cryptoService;
        this.passwordEncoder = passwordEncoder;
        this.trustedDevices = trustedDevices;
        this.messageService = messageService;
        this.operationLogger = operationLogger;
        this.smsCodeService = smsCodeService;
        this.tx = new TransactionTemplate(txManager);
    }

    // ------------------------------------------------------------------
    //  匿名：申请 / 查进度 / 重置
    // ------------------------------------------------------------------

    @Transactional
    public PasswordResetDtos.ApplyResult apply(PasswordResetDtos.ApplyRequest req, String ip) {
        String username = trim(req == null ? null : req.username());
        String phone = trim(req == null ? null : req.contactPhone());
        String tail = trim(req == null ? null : req.identityTail());

        if (username.isEmpty()) throw BusinessException.badRequest("请输入账号");
        if (phone == null || !phone.matches("\\d{11}")) {
            throw BusinessException.badRequest("请输入 11 位注册手机号");
        }
        if (tail == null || tail.length() < 4) {
            throw BusinessException.badRequest("请输入证件后 4 位（身份证或统一社会信用代码）");
        }
        String tail4 = tail.substring(tail.length() - 4);

        Long recent = mapper.selectCount(Wrappers.<PasswordResetRequest>lambdaQuery()
                .eq(PasswordResetRequest::getUsername, username)
                .in(PasswordResetRequest::getStatus,
                        List.of(PasswordResetRequest.PENDING, PasswordResetRequest.APPROVED))
                .ge(PasswordResetRequest::getCreatedAt, LocalDateTime.now().minusHours(24)));
        if (recent != null && recent >= MAX_APPLY_PER_DAY) {
            throw BusinessException.badRequest("该账号近期申请次数已达上限，请直接联系客服");
        }

        SysUser user = userMapper.selectOne(Wrappers.<SysUser>lambdaQuery()
                .eq(SysUser::getUsername, username)
                .last("LIMIT 1"));

        PasswordResetRequest row = new PasswordResetRequest();
        row.setRequestNo(nextRequestNo());
        row.setSource(PasswordResetRequest.SOURCE_MANUAL);
        row.setUsername(username);
        row.setContactPhone(phone);
        row.setIdentityTail(tail4);
        row.setNote(trim(req.note()));
        row.setIp(ip);
        row.setResetAttempts(0);
        row.setStatus(PasswordResetRequest.PENDING);

        if (user == null) {
            markInvalid(row, "账号不存在");
        } else if (!"PERSONAL".equals(user.getUserType()) && !"ENTERPRISE".equals(user.getUserType())) {
            // 管理员有自己的离线恢复入口，不该从这个匿名口子走
            markInvalid(row, "非个人/企业账号");
        } else if (!phone.equals(user.getPhone())) {
            markInvalid(row, "手机号与账号不匹配");
        } else if (!tailMatches(user, tail4)) {
            markInvalid(row, "证件后四位不匹配");
        } else {
            row.setUserId(user.getId());
            row.setUserType(user.getUserType());
        }

        mapper.insert(row);
        log.info("密码找回申请 {}：账号 {}，状态 {}", row.getRequestNo(), username, row.getStatus());
        return new PasswordResetDtos.ApplyResult(row.getRequestNo(),
                "已提交。若信息匹配，客服会电话核实；请记录申请编号以便查询进度。");
    }

    public PasswordResetDtos.StatusVO status(String requestNo, String phoneTail) {
        PasswordResetRequest row = requireByNo(requestNo, phoneTail);
        String status = row.getStatus();
        String remark = switch (status) {
            case PasswordResetRequest.REJECTED -> row.getReviewRemark();
            // 不暴露"账号不存在 / 手机号不匹配"的具体原因，否则等于告诉别人账号是否存在
            case PasswordResetRequest.INVALID -> "提交的信息未通过核实，请核对账号、手机号与证件后四位；仍不通过请联系客服";
            default -> null;
        };
        String tip = switch (status) {
            case PasswordResetRequest.PENDING -> "已提交，客服会电话核实，请保持手机畅通";
            case PasswordResetRequest.APPROVED -> "已通过核实，请向客服索取 6 位重置码后在此重置（10 分钟内有效）";
            case PasswordResetRequest.USED -> "密码已重置，请使用新密码登录";
            default -> null;
        };
        return new PasswordResetDtos.StatusVO(
                row.getRequestNo(), status, statusText(status),
                format(row.getCreatedAt()), format(row.getReviewedAt()), remark, tip);
    }

    public void confirm(PasswordResetDtos.ConfirmRequest req, String ip) {
        String code = trim(req == null ? null : req.code());
        if (code == null || !code.matches("\\d{6}")) {
            throw BusinessException.badRequest("请输入 6 位重置码");
        }
        PasswordResetRequest row = requireByNo(req.requestNo(), req.phoneTail());
        finishReset(row, code, req.newPassword(), ip);
    }

    // ------------------------------------------------------------------
    //  手机验证码自助重置（v5.100）
    //
    //  三步：发码 → 验码换一次性票据 → 凭票改密。
    //  为什么要票据：验证码只证明"手机在手"，如果验完码直接给改密权限，
    //  同一个验证码在 5 分钟内可以被反复使用；票据是一次性的、10 分钟过期。
    // ------------------------------------------------------------------

    /**
     * 发送重置验证码。
     *
     * <p>三条产品规则：
     * <ul>
     *   <li><b>企业账号只走人工</b>：注册手机号常是经办人个人号，离职后仍能重置企业账号；</li>
     *   <li><b>7 天冷却</b>：刚自助重置过就再来一次，多半不是本人在操作；</li>
     *   <li><b>不探测手机号</b>：号码未注册时也返回同一句话，只是不真发短信。</li>
     * </ul>
     */
    public PasswordResetDtos.SmsSendResult sendSms(String rawPhone, String ip) {
        String phone = trim(rawPhone);
        if (!phone.matches("1[3-9]\\d{9}")) {
            throw BusinessException.badRequest("请输入 11 位注册手机号");
        }
        // 通道没接就直接说原因，不能假装发送成功让人白等
        var channel = smsCodeService.channel();
        if (!channel.configured()) {
            throw BusinessException.badRequest(channel.reason());
        }

        SysUser user = findByPhone(phone);
        if (user != null) {
            if ("ADMIN".equals(user.getRole())) {
                // 管理员走离线恢复通道，不从这里走；对外仍装作已发送，避免暴露管理员手机号
                log.info("密码找回短信请求命中管理员账号，已忽略（应走离线恢复）");
                return smsSendResult(channel.codeMinutes(), channel.resendSeconds());
            }
            if ("ENTERPRISE".equals(user.getUserType())) {
                throw BusinessException.badRequest("企业账号不支持短信自助重置，请使用「人工核实」通道");
            }
            assertNotRecentlyResetBySms(user.getId());
        }

        if (user == null) {
            // 不存在的号码不发短信（省成本），但返回形状与成功一致
            return smsSendResult(channel.codeMinutes(), channel.resendSeconds());
        }

        var sent = smsCodeService.send(phone, SmsCode.RESET_PASSWORD, ip);
        return new PasswordResetDtos.SmsSendResult(true,
                "若该手机号已注册，验证码已发送，请注意查收",
                sent.expireSeconds(), sent.resendSeconds());
    }

    /** 校验验证码并换一张一次性票据（不返回 token：手机在手 ≠ 已登录） */
    @Transactional
    public PasswordResetDtos.SmsTicketVO verifySms(String rawPhone, String rawCode, String ip) {
        String phone = trim(rawPhone);
        String code = trim(rawCode);
        if (!phone.matches("1[3-9]\\d{9}")) {
            throw BusinessException.badRequest("请输入 11 位注册手机号");
        }
        if (!code.matches("\\d{6}")) {
            throw BusinessException.badRequest("请输入 6 位验证码");
        }
        var channel = smsCodeService.channel();
        if (!channel.configured()) {
            throw BusinessException.badRequest(channel.reason());
        }

        SysUser user = findByPhone(phone);
        // 不存在 / 管理员 / 企业账号：统一一句话，不告诉对方"这个号码是企业账号"
        if (user == null || "ADMIN".equals(user.getRole())
                || "ENTERPRISE".equals(user.getUserType())) {
            throw BusinessException.badRequest("验证码不正确或已失效，请重新获取");
        }
        assertNotRecentlyResetBySms(user.getId());

        if (!smsCodeService.consume(phone, SmsCode.RESET_PASSWORD, code)) {
            throw BusinessException.badRequest("验证码不正确或已失效，请重新获取");
        }

        String ticket = randomTicket();
        String requestNo = nextSmsRequestNo();
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime expiresAt = now.plusMinutes(CODE_MINUTES);

        PasswordResetRequest row = new PasswordResetRequest();
        row.setRequestNo(requestNo);
        row.setUserId(user.getId());
        row.setUsername(user.getUsername());
        row.setUserType(user.getUserType());
        row.setContactPhone(phone);
        row.setSource(PasswordResetRequest.SOURCE_SMS);
        row.setStatus(PasswordResetRequest.APPROVED);
        row.setResetCodeHash(hash(requestNo + ":" + ticket));
        row.setResetExpiresAt(expiresAt);
        row.setResetAttempts(0);
        // 无人值守：核实人写死为"短信自助"，与人工记录区分
        row.setReviewedBy("短信自助");
        row.setReviewedAt(now);
        row.setIp(ip);
        mapper.insert(row);

        log.info("短信自助重置换票成功：账号 {}，申请 {}", user.getUsername(), requestNo);
        return new PasswordResetDtos.SmsTicketVO(requestNo, ticket, format(expiresAt),
                "验证通过，请在 10 分钟内设置新密码");
    }

    /** 凭票据设置新密码（票据一次性、10 分钟有效） */
    public void confirmSms(PasswordResetDtos.SmsConfirmRequest req, String ip) {
        String requestNo = trim(req == null ? null : req.requestNo());
        String ticket = trim(req == null ? null : req.ticket());
        if (requestNo.isEmpty() || ticket.isEmpty()) {
            throw BusinessException.badRequest("重置会话已失效，请重新验证手机号");
        }
        PasswordResetRequest row = mapper.selectOne(Wrappers.<PasswordResetRequest>lambdaQuery()
                .eq(PasswordResetRequest::getRequestNo, requestNo)
                .eq(PasswordResetRequest::getSource, PasswordResetRequest.SOURCE_SMS)
                .last("LIMIT 1"));
        if (row == null) {
            throw BusinessException.badRequest("重置会话不存在或已失效，请重新验证手机号");
        }
        finishReset(row, ticket, req.newPassword(), ip);
    }

    /**
     * 两条通道共用的"验证凭证 → 改密 → 踢会话 → 审计 → 站内信"。
     *
     * <p>之所以抽出来：人工重置与短信重置的终点完全一样，如果各写一遍，
     * 以后调整密码策略或会话失效口径，必然漏掉其中一条。
     */
    private void finishReset(PasswordResetRequest row, String code, String newPassword, String ip) {
        LocalDateTime now = LocalDateTime.now();
        boolean bySms = PasswordResetRequest.SOURCE_SMS.equals(row.getSource());

        if (!PasswordResetRequest.APPROVED.equals(row.getStatus())) {
            throw BusinessException.badRequest("该申请当前不能重置，请先查看进度");
        }
        if (row.getResetExpiresAt() == null || row.getResetExpiresAt().isBefore(now)) {
            throw BusinessException.badRequest(bySms
                    ? "验证已超时，请重新获取验证码"
                    : "重置码已过期，请联系客服重新获取");
        }
        int attempts = row.getResetAttempts() == null ? 0 : row.getResetAttempts();
        if (attempts >= MAX_ATTEMPTS) {
            throw BusinessException.badRequest(bySms
                    ? "尝试次数过多，请重新验证手机号"
                    : "错误次数过多，请重新提交申请");
        }

        String expected = hash(row.getRequestNo() + ":" + code);
        if (!expected.equals(row.getResetCodeHash())) {
            int next = attempts + 1;
            var update = Wrappers.<PasswordResetRequest>lambdaUpdate()
                    .eq(PasswordResetRequest::getId, row.getId())
                    .set(PasswordResetRequest::getResetAttempts, next);
            if (next >= MAX_ATTEMPTS) {
                update.set(PasswordResetRequest::getStatus, PasswordResetRequest.REJECTED)
                        .set(PasswordResetRequest::getReviewRemark,
                                bySms ? "短信重置验证连续错误 5 次，已作废" : "重置码连续错误 5 次，已作废");
            }
            mapper.update(null, update);
            throw BusinessException.badRequest(bySms
                    ? "重置验证已失效，请重新验证手机号"
                    : "重置码不正确，还可尝试 " + Math.max(0, MAX_ATTEMPTS - next) + " 次");
        }

        SecurityPolicy policy = policyService.load();
        PasswordRules.assertStrong(newPassword,
                policy == null ? null : policy.getPasswordMinLength(),
                policy == null || policy.getRequireComplexity() == null
                        ? null : policy.getRequireComplexity() == 1);

        SysUser user = userMapper.selectById(row.getUserId());
        if (user == null) {
            throw BusinessException.badRequest("账号不存在，请联系客服");
        }

        int version = user.getTokenVersion() == null ? 0 : user.getTokenVersion();
        String encoded = passwordEncoder.encode(newPassword);
        AdminPrincipal actor = new AdminPrincipal(user.getId(), user.getUsername(),
                user.getRole() == null ? "USER" : user.getRole(), Set.of(), null, false, ip, null,
                user.getUserType());
        // 这几步要么全成功、要么全不做：改了一半会出现"密码变了但申请还没标完成"
        tx.executeWithoutResult(status -> {
            userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                    .eq(SysUser::getId, user.getId())
                    .set(SysUser::getPassword, encoded)
                    // 旧会话立即失效：密码换了，别让已经在线的会话继续用
                    .set(SysUser::getTokenVersion, version + 1)
                    .set(SysUser::getPasswordChangedAt, now));

            mapper.update(null, Wrappers.<PasswordResetRequest>lambdaUpdate()
                    .eq(PasswordResetRequest::getId, row.getId())
                    .set(PasswordResetRequest::getStatus, PasswordResetRequest.USED)
                    .set(PasswordResetRequest::getUsedAt, now)
                    .set(PasswordResetRequest::getResetCodeHash, null)
                    .set(PasswordResetRequest::getResetExpiresAt, null));

            // 信任设备是"免二次验证"的旁路，改密必须一并作废
            trustedDevices.revokeAll(user.getId(), bySms ? "手机验证码自助重置" : "密码找回");

            operationLogger.entry(actor, "账号安全", AuditActions.PASSWORD_RESET_DONE)
                    .target(AuditTarget.RESET, (bySms ? "自助重置 " : "申请 ") + row.getRequestNo())
                    .detail(bySms
                            ? "通过手机验证码自助重置登录密码，并强制下线所有会话（来源 IP " + ip + "）"
                            : "通过密码找回流程重置登录密码，并强制下线所有会话")
                    .diff("旧密码", "已重置")
                    .write();
        });

        try {
            messageService.push(user.getId(), "SYSTEM",
                    bySms ? "登录密码已通过手机验证码重置" : "登录密码已通过找回重置",
                    (bySms
                            ? "你的账号通过「手机验证码」自助重置了登录密码，所有已登录设备已下线。"
                            : "你的账号通过「忘记密码」流程重置了登录密码，所有已登录设备已下线。")
                            + "如非本人操作，请立即联系客服并修改密码。", "/my/profile");
        } catch (Exception e) {
            log.warn("密码找回的站内信发送失败（不影响重置）：{}", e.toString());
        }
        log.info("{} {} 完成密码重置，账号 {}", bySms ? "短信自助" : "人工找回",
                row.getRequestNo(), user.getUsername());
    }

    // ------------------------------------------------------------------
    //  后台：列表 / 批准 / 驳回
    // ------------------------------------------------------------------

    public PageData<PasswordResetDtos.AdminRowVO> adminList(String status, String keyword,
                                                            String source, int page, int size) {
        int p = Math.max(1, page);
        int s = size < 1 ? 10 : Math.min(size, 50);
        LambdaQueryWrapper<PasswordResetRequest> wrapper = Wrappers.lambdaQuery();
        if (notBlank(status)) {
            wrapper.eq(PasswordResetRequest::getStatus, status.trim().toUpperCase());
        } else {
            // 默认只看待处理：未匹配的（INVALID）只在显式筛选时出现，免得刷屏
            wrapper.eq(PasswordResetRequest::getStatus, PasswordResetRequest.PENDING);
        }
        if (notBlank(source)) {
            wrapper.eq(PasswordResetRequest::getSource, source.trim().toUpperCase());
        }
        String kw = trim(keyword);
        if (!kw.isEmpty()) {
            wrapper.and(w -> w.like(PasswordResetRequest::getUsername, kw)
                    .or().like(PasswordResetRequest::getRequestNo, kw)
                    .or().like(PasswordResetRequest::getContactPhone, kw));
        }
        // 本项目没有注册 MyBatis-Plus 分页插件（其它列表服务同样是手写 count + LIMIT），
        // 直接用 selectPage 会出现「有数据但 total=0」，前端分页因此永远不出现。
        Long total = mapper.selectCount(wrapper);
        int offset = (p - 1) * s;
        wrapper.orderByDesc(PasswordResetRequest::getCreatedAt)
                .last("LIMIT " + offset + "," + s);
        List<PasswordResetRequest> records = mapper.selectList(wrapper);
        List<PasswordResetDtos.AdminRowVO> rows = records.stream()
                .map(r -> new PasswordResetDtos.AdminRowVO(
                        r.getId(), r.getRequestNo(), r.getUsername(), r.getUserType(),
                        r.getContactPhone(), r.getIdentityTail(), r.getNote(),
                        r.getSource(), sourceText(r.getSource()),
                        r.getStatus(), statusText(r.getStatus()), r.getInvalidReason(),
                        r.getReviewRemark(), r.getReviewedBy(), format(r.getReviewedAt()),
                        format(r.getResetExpiresAt()), format(r.getUsedAt()), format(r.getCreatedAt())))
                .toList();
        return PageData.of(rows, total == null ? 0 : total, p, s);
    }

    @Transactional
    public PasswordResetDtos.ApproveResult approve(Long id, AdminPrincipal actor) {
        PasswordResetRequest row = mapper.selectById(id);
        if (row == null) throw BusinessException.badRequest("申请不存在");
        if (PasswordResetRequest.SOURCE_SMS.equals(row.getSource())) {
            // 短信自助是"用户自己走完验证"的路径，后台再生成一把重置码等于绕开手机验证
            throw BusinessException.badRequest("短信自助记录由用户自行完成，后台不能生成重置码");
        }
        LocalDateTime now = LocalDateTime.now();
        boolean pending = PasswordResetRequest.PENDING.equals(row.getStatus());
        // 已批准但码过期：允许重新生成（用户没来得及用，不该让他重填申请）
        boolean expired = PasswordResetRequest.APPROVED.equals(row.getStatus())
                && (row.getResetExpiresAt() == null || row.getResetExpiresAt().isBefore(now));
        if (!pending && !expired) {
            throw BusinessException.badRequest("仅待核实或已过期的申请可以生成重置码");
        }
        if (row.getUserId() == null) {
            throw BusinessException.badRequest("该申请未匹配到账号，不能批准");
        }

        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        LocalDateTime expiresAt = now.plusMinutes(CODE_MINUTES);
        mapper.update(null, Wrappers.<PasswordResetRequest>lambdaUpdate()
                .eq(PasswordResetRequest::getId, id)
                .set(PasswordResetRequest::getStatus, PasswordResetRequest.APPROVED)
                .set(PasswordResetRequest::getResetCodeHash, hash(row.getRequestNo() + ":" + code))
                .set(PasswordResetRequest::getResetExpiresAt, expiresAt)
                .set(PasswordResetRequest::getResetAttempts, 0)
                .set(PasswordResetRequest::getReviewRemark, null)
                .set(PasswordResetRequest::getReviewedBy, actor == null ? null : actor.username())
                .set(PasswordResetRequest::getReviewedAt, now));

        operationLogger.entry(actor, "账号安全", AuditActions.PASSWORD_RESET_APPROVE)
                .target(AuditTarget.RESET, "申请 " + row.getRequestNo())
                .detail("核实通过，生成 6 位重置码（10 分钟有效），需电话/当面告知本人")
                .diff("待核实", "已批准")
                .write();
        log.info("申请 {} 已批准，操作人 {}", row.getRequestNo(), actor == null ? "-" : actor.username());

        return new PasswordResetDtos.ApproveResult(code, format(expiresAt),
                row.getUsername(), row.getContactPhone());
    }

    @Transactional
    public void reject(Long id, String remark, AdminPrincipal actor) {
        String text = trim(remark);
        if (text.isEmpty()) throw BusinessException.badRequest("请填写驳回原因，用户会看到");
        PasswordResetRequest row = mapper.selectById(id);
        if (row == null) throw BusinessException.badRequest("申请不存在");
        if (PasswordResetRequest.SOURCE_SMS.equals(row.getSource())) {
            throw BusinessException.badRequest("短信自助记录无需人工处理");
        }
        if (!PasswordResetRequest.PENDING.equals(row.getStatus())) {
            throw BusinessException.badRequest("仅待核实的申请可以驳回");
        }
        mapper.update(null, Wrappers.<PasswordResetRequest>lambdaUpdate()
                .eq(PasswordResetRequest::getId, id)
                .set(PasswordResetRequest::getStatus, PasswordResetRequest.REJECTED)
                .set(PasswordResetRequest::getReviewRemark, text)
                .set(PasswordResetRequest::getReviewedBy, actor == null ? null : actor.username())
                .set(PasswordResetRequest::getReviewedAt, LocalDateTime.now()));

        operationLogger.entry(actor, "账号安全", AuditActions.PASSWORD_RESET_REJECT)
                .target(AuditTarget.RESET, "申请 " + row.getRequestNo())
                .detail("驳回密码找回申请：" + text)
                .diff("待核实", "已驳回")
                .write();
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    private void markInvalid(PasswordResetRequest row, String reason) {
        row.setStatus(PasswordResetRequest.INVALID);
        row.setInvalidReason(reason);
    }

    private SysUser findByPhone(String phone) {
        return userMapper.selectOne(Wrappers.<SysUser>lambdaQuery()
                .eq(SysUser::getPhone, phone)
                .last("LIMIT 1"));
    }

    /**
     * 7 天内已经短信自助重置过一次：不再放行。
     *
     * <p>短信只证明"手机在手"，证明不了"号主没换"。刚重置完又来一次，
     * 更可能是号码被回收、或有人捡到手机，所以强制转人工。
     */
    private void assertNotRecentlyResetBySms(Long userId) {
        Long recent = mapper.selectCount(Wrappers.<PasswordResetRequest>lambdaQuery()
                .eq(PasswordResetRequest::getUserId, userId)
                .eq(PasswordResetRequest::getSource, PasswordResetRequest.SOURCE_SMS)
                .eq(PasswordResetRequest::getStatus, PasswordResetRequest.USED)
                .ge(PasswordResetRequest::getCreatedAt, LocalDateTime.now().minusDays(7)));
        if (recent != null && recent > 0) {
            throw BusinessException.badRequest(
                    "该账号 7 天内已通过短信重置过密码，如需再次重置请使用「人工核实」通道");
        }
    }

    /** 不存在的号码也返回同一句话，避免这个匿名接口被用来探测手机号是否注册 */
    private PasswordResetDtos.SmsSendResult smsSendResult(int codeMinutes, int resendSeconds) {
        return new PasswordResetDtos.SmsSendResult(true,
                "若该手机号已注册，验证码已发送，请注意查收",
                codeMinutes * 60, resendSeconds);
    }

    private String nextSmsRequestNo() {
        for (int i = 0; i < 5; i++) {
            String no = "SR" + LocalDateTime.now().format(NO_DATE)
                    + String.format("%06d", RANDOM.nextInt(1_000_000));
            Long exists = mapper.selectCount(Wrappers.<PasswordResetRequest>lambdaQuery()
                    .eq(PasswordResetRequest::getRequestNo, no));
            if (exists == null || exists == 0) return no;
        }
        throw BusinessException.badRequest("系统繁忙，请稍后重试");
    }

    /** 32 位十六进制票据：只在本会话里流转，不写日志、不回显 */
    private static String randomTicket() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private PasswordResetRequest requireByNo(String requestNo, String phoneTail) {
        String no = trim(requestNo);
        String tail = trim(phoneTail);
        if (no.isEmpty()) throw BusinessException.badRequest("请输入申请编号");
        PasswordResetRequest row = mapper.selectOne(Wrappers.<PasswordResetRequest>lambdaQuery()
                .eq(PasswordResetRequest::getRequestNo, no).last("LIMIT 1"));
        if (row == null) throw BusinessException.badRequest("没有找到该申请，请核对编号");
        if (tail == null || tail.length() < 4
                || !phoneTailOf(row.getContactPhone()).equals(tail.substring(tail.length() - 4))) {
            throw BusinessException.badRequest("手机号后四位不匹配");
        }
        return row;
    }

    /** 证件后四位：个人看身份证，企业也可用统一社会信用代码 */
    private boolean tailMatches(SysUser user, String tail4) {
        String idCard = decryptQuietly(user.getIdCard());
        if (idCard != null && idCard.length() >= 4 && idCard.endsWith(tail4)) return true;
        String credit = user.getCreditCode();
        return credit != null && credit.length() >= 4 && credit.endsWith(tail4);
    }

    /** 证件号是 AES 存储，解密失败（密钥变更 / 脏数据）只影响这一个校验维度，不该抛给用户 */
    private String decryptQuietly(String cipher) {
        if (cipher == null || cipher.isBlank()) return null;
        try {
            return cryptoService.decrypt(cipher);
        } catch (Exception e) {
            log.warn("证件号解密失败，跳过该维度校验：{}", e.getMessage());
            return null;
        }
    }

    private String nextRequestNo() {
        for (int i = 0; i < 5; i++) {
            String no = "PR" + LocalDateTime.now().format(NO_DATE)
                    + String.format("%06d", RANDOM.nextInt(1_000_000));
            Long exists = mapper.selectCount(Wrappers.<PasswordResetRequest>lambdaQuery()
                    .eq(PasswordResetRequest::getRequestNo, no));
            if (exists == null || exists == 0) return no;
        }
        throw BusinessException.badRequest("系统繁忙，请稍后重试");
    }

    private static String hash(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static String statusText(String status) {
        return switch (status == null ? "" : status) {
            case PasswordResetRequest.PENDING -> "待核实";
            case PasswordResetRequest.APPROVED -> "已批准";
            case PasswordResetRequest.REJECTED -> "已驳回";
            case PasswordResetRequest.USED -> "已完成";
            case PasswordResetRequest.INVALID -> "未通过核实";
            default -> status;
        };
    }

    private static String sourceText(String source) {
        return switch (source == null ? "" : source) {
            case PasswordResetRequest.SOURCE_SMS -> "短信自助";
            case PasswordResetRequest.SOURCE_MANUAL -> "人工核实";
            default -> source;
        };
    }

    private static String maskPhone(String phone) {
        if (phone == null || phone.length() != 11) return phone;
        return phone.substring(0, 3) + "****" + phone.substring(7);
    }

    private static String phoneTailOf(String phone) {
        if (phone == null || phone.length() < 4) return "";
        return phone.substring(phone.length() - 4);
    }

    private static String format(LocalDateTime time) {
        return time == null ? null : time.format(STAMP);
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
