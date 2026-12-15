package com.asset.module.usercenter.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.notice.service.AdminNoticeService;
import com.asset.module.sms.dto.SmsDtos;
import com.asset.module.sms.service.SmsCodeService;
import com.asset.module.usercenter.dto.MyDtos;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 账号自助：改密码 / 注销申请与撤回 / 被封禁账号自助申诉。
 *
 * <p>注销与解封都只把状态写成 {@code PENDING}，复核动作仍然在后台
 * （{@code AdminUserService.reviewCancel} / {@code reviewUnban}），
 * 用户端不能自己改自己的账号状态，这条边界不因为"接了接口"就放开。
 */
@Service
public class MyAccountService {

    private final SysUserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final MyMessageService messageService;
    private final AdminNoticeService noticeService;
    /** 信任设备：改密后作废，密码换了没人能继续用旧设备的免密 */
    private final com.asset.module.auth.service.TrustedDeviceService trustedDevices;
    private final com.asset.module.sms.service.SmsCodeService smsCodes;

    public MyAccountService(SysUserMapper userMapper,
                            PasswordEncoder passwordEncoder,
                            MyMessageService messageService,
                            AdminNoticeService noticeService,
                            com.asset.module.auth.service.TrustedDeviceService trustedDevices,
                            com.asset.module.sms.service.SmsCodeService smsCodes) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.messageService = messageService;
        this.noticeService = noticeService;
        this.trustedDevices = trustedDevices;
        this.smsCodes = smsCodes;
    }

    @Transactional
    public void changePassword(Long userId, MyDtos.PasswordRequest req) {
        SysUser user = requireUser(userId);
        String oldPwd = req.oldPassword() == null ? "" : req.oldPassword();
        String newPwd = req.newPassword() == null ? "" : req.newPassword();
        if (!passwordEncoder.matches(oldPwd, user.getPassword())) {
            throw BusinessException.badRequest("原密码不正确");
        }
        if (newPwd.equals(oldPwd)) {
            throw BusinessException.badRequest("新密码不能与原密码相同");
        }
        assertPasswordPolicy(newPwd);
        // 高危操作二次验证：普通用户/企业改密码前必须证明持有当前绑定手机。
        // 管理员不叠加短信校验——他们本就受后台治理（动态口令 + 复核）约束，
        // 且当前短信未接入，若强制会把后台自助改密整条路径锁死（管理死锁）。
        // 验证码放在其它校验之后消费，避免原密码错误时白白作废一张有效的码。
        if ("ADMIN".equals(user.getRole())) {
            // 管理员：跳过短信验证码，走既有治理机制
        } else {
            String phone = user.getPhone();
            if (phone == null || phone.isBlank()) {
                throw BusinessException.badRequest("账号未绑定手机号，无法自助改密；请通过找回密码或联系客服处理");
            }
            if (!smsCodes.consume(phone, com.asset.module.sms.entity.SmsCode.CHANGE_PASSWORD, req.code())) {
                throw BusinessException.badRequest("手机验证码不正确或已失效");
            }
        }
        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, userId)
                .set(SysUser::getPassword, passwordEncoder.encode(newPwd))
                .set(SysUser::getFailedAttempts, 0)
                .set(SysUser::getLockedUntil, null)
                // 会话版本 +1：改密前签发的 token 全部失效，否则"密码被别人改了、旧会话还能用"
                .setSql("token_version = token_version + 1")
                // 密码轮换策略从这个时间点重新计时
                .set(SysUser::getPasswordChangedAt, LocalDateTime.now()));
        trustedDevices.revokeAll(userId, "修改密码");
        messageService.push(userId, "SYSTEM", "登录密码已修改",
                "你的登录密码已修改成功，其他设备上的登录状态已失效，请用新密码重新登录。如非本人操作，请立即联系平台客服。",
                "/my/profile");
    }

    /**
     * 自助修改展示资料（昵称 / 单位名称）。
     *
     * <p>只更新"展示字段"：登录账号、角色、状态、认证结果都不接受前端传值。
     * <b>真实姓名不接受自助修改</b>——它由实名认证审核通过后同步（CertificationService），
     * 是身份凭据的一部分，用户随手一改就能冒充他人，等于把实名认证架空。
     * <b>手机号也不接受在这里改</b>——换绑必须先验证当前手机（见 phone 换绑接口）。
     * 归属只认 token 里的 userId，传别人的 id 也没用。
     */
    @Transactional
    public void updateProfile(Long userId, MyDtos.ProfileRequest req) {
        SysUser user = requireUser(userId);
        String nickname = trimToNull(req.nickname());
        if (nickname == null) throw BusinessException.badRequest("昵称不能为空");
        if (nickname.length() > 32) throw BusinessException.badRequest("昵称最多 32 个字符");

        boolean enterprise = "ENTERPRISE".equals(user.getRole());
        String company = trimToNull(req.company());
        if (enterprise && company == null) throw BusinessException.badRequest("单位名称不能为空");
        if (company != null && company.length() > 64) {
            throw BusinessException.badRequest("单位名称最多 64 个字符");
        }

        // 刻意不 set realName / phone：前者由实名认证同步，后者走换绑流程
        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, userId)
                .set(SysUser::getNickname, nickname)
                .set(SysUser::getCompany, enterprise ? company : user.getCompany())
                .set(SysUser::getUpdatedAt, LocalDateTime.now()));
    }

    /**
     * 自助改密第一步：向"当前绑定的手机号"发验证码（场景 CHANGE_PASSWORD）。
     *
     * <p>往当前号发码而非新号——目的是证明操作者持有账号绑定的手机。
     * 未绑定手机号的账号直接拒绝（其改密入口应被前端锁定，走找回密码通道）；
     * 未接短信通道时 {@link SmsCodeService#send} 抛人话提示，前端原样展示。
     */
    public com.asset.module.sms.dto.SmsDtos.SendResult sendPasswordCode(Long userId, String ip) {
        SysUser user = requireUser(userId);
        if (user.getPhone() == null || user.getPhone().isBlank()) {
            throw BusinessException.badRequest("账号未绑定手机号，无法自助改密；请通过找回密码或联系客服处理");
        }
        return smsCodes.send(user.getPhone(), com.asset.module.sms.entity.SmsCode.CHANGE_PASSWORD, ip);
    }

    /**
     * 换绑手机第一步：向"当前绑定的手机号"发验证码。
     *
     * <p>打给旧号而不是新号——换绑要证明"我是这个号的机主"，
     * 往新号发码只能证明新号可用，任何人都能拿别人的手机号发起换绑。
     * 未接短信通道时 {@link SmsCodeService#send} 会抛出人话提示，前端原样展示。
     */
    public SmsDtos.SendResult sendPhoneCode(Long userId, String ip) {
        SysUser user = requireUser(userId);
        if (user.getPhone() == null || user.getPhone().isBlank()) {
            throw BusinessException.badRequest("账号未绑定手机号，无法验证身份，请联系客服");
        }
        return smsCodes.send(user.getPhone(), "BIND_PHONE", ip);
    }

    /**
     * 换绑手机第二步：校验"当前手机号"收到的验证码，通过后换绑。
     *
     * <p>新号唯一性、格式、验证码都在这里收口；验证码绑的是旧号，
     * 所以即便 newPhone 与旧号相同也会被唯一性/无变化校验挡掉。
     */
    @Transactional
    public void bindPhone(Long userId, MyDtos.BindPhoneRequest req) {
        SysUser user = requireUser(userId);
        String oldPhone = user.getPhone();
        if (oldPhone == null || oldPhone.isBlank()) {
            throw BusinessException.badRequest("账号未绑定手机号，无法换绑");
        }
        String newPhone = req.newPhone() == null ? "" : req.newPhone().trim();
        if (!newPhone.matches("1[3-9]\\d{9}")) {
            throw BusinessException.badRequest("手机号格式不正确");
        }
        if (newPhone.equals(oldPhone)) {
            throw BusinessException.badRequest("新手机号不能与当前手机号相同");
        }
        Long occupied = userMapper.selectCount(Wrappers.<SysUser>lambdaQuery()
                .eq(SysUser::getPhone, newPhone)
                .ne(SysUser::getId, userId));
        if (occupied != null && occupied > 0) {
            throw BusinessException.badRequest("该手机号已被其他账号使用");
        }
        if (!smsCodes.consume(oldPhone, "BIND_PHONE", req.code())) {
            throw BusinessException.badRequest("验证码不正确或已失效");
        }
        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, userId)
                .set(SysUser::getPhone, newPhone)
                .set(SysUser::getUpdatedAt, LocalDateTime.now()));
        messageService.push(userId, "SYSTEM", "手机号已换绑",
                "你的账号手机号已由 " + maskPhone(oldPhone) + " 换绑为 " + maskPhone(newPhone)
                        + "。如非本人操作，请立即联系客服。",
                "/my/profile");
    }

    private static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) return "****";
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    @Transactional
    public void cancelRequest(Long userId, String reason) {
        SysUser user = requireUser(userId);
        if ("ADMIN".equals(user.getRole())) {
            throw BusinessException.forbidden("管理员账号请在「系统管理 → 管理员」中处理");
        }
        if (user.getDeleted() != null && user.getDeleted() == 1) {
            throw BusinessException.badRequest("该账号已注销");
        }
        if ("PENDING".equals(user.getCancelStatus())) {
            throw BusinessException.badRequest("注销申请已提交，请勿重复申请");
        }
        if (reason == null || reason.isBlank()) {
            throw BusinessException.badRequest("请填写注销原因");
        }
        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, userId)
                .set(SysUser::getCancelStatus, "PENDING")
                .set(SysUser::getCancelReason, reason.trim())
                .set(SysUser::getCancelRequestedAt, LocalDateTime.now())
                .set(SysUser::getCancelReviewRemark, null)
                .set(SysUser::getCancelHandledAt, null));
        // 后台待办走协同消息，不进用户端系统消息（消息域隔离）
        noticeService.push("CANCEL", "有新的注销申请",
                displayName(user) + " 提交了账号注销申请，请在「用户管理 / 企业管理」复核。",
                "/admin/users", "ALL");
    }

    @Transactional
    public void cancelWithdraw(Long userId) {
        SysUser user = requireUser(userId);
        if (!"PENDING".equals(user.getCancelStatus())) {
            throw BusinessException.badRequest("当前没有待处理的注销申请");
        }
        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, userId)
                .set(SysUser::getCancelStatus, "NONE")
                .set(SysUser::getCancelReason, null)
                .set(SysUser::getCancelRequestedAt, null)
                .set(SysUser::getCancelReviewRemark, null)
                .set(SysUser::getCancelHandledAt, null));
    }

    /**
     * 匿名自助解封申请。
     *
     * <p>被封禁账号登录时会被 403 挡住，无法拿到 token，因此这个接口必须匿名，
     * 并且用「用户名 + 密码」证明是本人：否则任何人都能替别人刷一条申诉。
     * 只接受封禁中的个人 / 企业账号，管理员停用走上级管理员，不走这里。
     */
    @Transactional
    public void unbanRequest(MyDtos.UnbanRequest req) {
        String username = req.username() == null ? "" : req.username().trim();
        SysUser user = username.isEmpty() ? null : userMapper.selectByUsernameIncludingDeleted(username);
        if (user == null || !passwordEncoder.matches(
                req.password() == null ? "" : req.password(), user.getPassword())) {
            throw BusinessException.unauthorized("账号或密码不正确");
        }
        if (user.getDeleted() != null && user.getDeleted() == 1) {
            throw BusinessException.badRequest("该账号已注销，无法申请解封");
        }
        if ("ADMIN".equals(user.getRole())) {
            throw BusinessException.forbidden("管理员账号停用请联系系统管理员");
        }
        if (user.getStatus() != null && user.getStatus() == 1) {
            throw BusinessException.badRequest("该账号当前未被封禁");
        }
        if ("PENDING".equals(user.getUnbanStatus())) {
            throw BusinessException.badRequest("解封申请已提交，请等待复核");
        }
        if (req.reason() == null || req.reason().isBlank()) {
            throw BusinessException.badRequest("请填写解封理由");
        }
        userMapper.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, user.getId())
                .set(SysUser::getUnbanStatus, "PENDING")
                .set(SysUser::getUnbanReason, req.reason().trim())
                .set(SysUser::getUnbanRequestedAt, LocalDateTime.now())
                .set(SysUser::getUnbanRequestedBy, "SELF")
                .set(SysUser::getUnbanReviewRemark, null)
                .set(SysUser::getUnbanHandledAt, null));
        noticeService.push("UNBAN", "有新的解封申请",
                displayName(user) + " 提交了解封申请，请在「用户管理 / 企业管理」复核。",
                "/admin/users", "ALL");
    }

    private static String displayName(SysUser user) {
        if (user.getCompany() != null && !user.getCompany().isBlank()) return user.getCompany();
        if (user.getNickname() != null && !user.getNickname().isBlank()) return user.getNickname();
        return user.getUsername();
    }

    private SysUser requireUser(Long userId) {
        SysUser user = userId == null ? null : userMapper.selectById(userId);
        if (user == null) throw BusinessException.unauthorized("请先登录");
        return user;
    }

    /** 与前端 UserProfileView 的校验规则一致：8-32 位、字母数字、至少一个特殊字符 */
    private void assertPasswordPolicy(String password) {
        if (password.length() < 8 || password.length() > 32) {
            throw BusinessException.badRequest("密码长度 8-32 位");
        }
        if (!password.matches(".*[A-Za-z].*") || !password.matches(".*\\d.*")) {
            throw BusinessException.badRequest("密码需同时包含字母和数字");
        }
        if (!password.matches(".*[^A-Za-z0-9].*")) {
            throw BusinessException.badRequest("密码需包含至少一个特殊字符");
        }
    }
}
