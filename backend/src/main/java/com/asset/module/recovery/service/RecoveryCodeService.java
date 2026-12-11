package com.asset.module.recovery.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminAccountService;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.message.entity.SysMessage;
import com.asset.module.message.mapper.SysMessageMapper;
import com.asset.module.recovery.dto.RecoveryRequest;
import com.asset.module.recovery.entity.RecoveryCode;
import com.asset.module.recovery.mapper.RecoveryCodeMapper;
import com.asset.security.AdminPermission;
import com.asset.security.AdminPrincipal;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 系统管理员离线应急恢复。
 *
 * <p>SYSTEM 是唯一最高层，忘记密码或被锁死时没人能在后台重置它——
 * 所以必须留一条**不依赖登录态**的兜底通道，但这条通道本身不能成为后门：
 * <ol>
 *   <li><b>一次性恢复码</b>：库里只存 {@code sha256(accountId:code)}，明文只在生成时展示一次；
 *       生成即作废旧码，用完置 {@code used_at}，7 天过期；</li>
 *   <li><b>双人</b>：还要另一名启用中的 SUPER 输入自己的账号密码，
 *       且复核人不能是恢复对象本人；</li>
 *   <li><b>留痕与告警</b>：写 {@code RECOVER_SYSTEM} 审计，并给 SYSTEM 与复核人各发一条站内信；</li>
 *   <li><b>重置即下线</b>：复用 {@code resetPasswordDirect}（密码强度校验 +
 *       {@code token_version + 1}），旧会话全部失效。</li>
 * </ol>
 */
@Service
public class RecoveryCodeService {

    private static final Logger log = LoggerFactory.getLogger(RecoveryCodeService.class);

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXY23456789";
    private static final int EXPIRE_DAYS = 7;
    /** 同一 IP 每小时最多尝试 10 次，避免拿这个接口撞恢复码 */
    private static final int MAX_ATTEMPTS_PER_HOUR = 10;

    private final RecoveryCodeMapper mapper;
    private final SysUserMapper userMapper;
    private final SysMessageMapper messageMapper;
    private final AdminAccountService accountService;
    private final AdminOperationLogger operationLogger;
    private final PasswordEncoder passwordEncoder;
    private final JdbcTemplate jdbc;
    private final SecureRandom random = new SecureRandom();

    /** ip → [本小时尝试次数, 小时序号] */
    private final Map<String, int[]> attempts = new ConcurrentHashMap<>();

    public RecoveryCodeService(RecoveryCodeMapper mapper,
                               SysUserMapper userMapper,
                               SysMessageMapper messageMapper,
                               AdminAccountService accountService,
                               AdminOperationLogger operationLogger,
                               PasswordEncoder passwordEncoder,
                               JdbcTemplate jdbc) {
        this.mapper = mapper;
        this.userMapper = userMapper;
        this.messageMapper = messageMapper;
        this.accountService = accountService;
        this.operationLogger = operationLogger;
        this.passwordEncoder = passwordEncoder;
        this.jdbc = jdbc;
    }

    /** 生成恢复码：仅 SYSTEM 本人，明文只返回这一次 */
    @Transactional
    public Map<String, Object> generate(AdminPrincipal actor) {
        if (actor == null || !actor.isSystem()) {
            throw BusinessException.forbidden("只有系统管理员可以生成恢复码");
        }
        // 生成新码即作废旧码：永远只保留一个有效码
        jdbc.update("UPDATE sys_recovery_code SET used_at = NOW()"
                + " WHERE account_id = ? AND used_at IS NULL", actor.accountId());

        String code = "RC-" + block() + "-" + block() + "-" + block();
        LocalDateTime expiresAt = LocalDateTime.now().plusDays(EXPIRE_DAYS);
        RecoveryCode row = new RecoveryCode();
        row.setAccountId(actor.accountId());
        row.setCodeHash(sha256(actor.accountId() + ":" + code));
        row.setExpiresAt(expiresAt);
        mapper.insert(row);

        operationLogger.log(actor, "管理员", "RECOVERY_CODE", "管理员", actor.username(),
                "生成离线应急恢复码（仅显示一次）", "expiresAt=" + expiresAt,
                "无有效恢复码", "已生成（7 天有效）");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("code", code);
        data.put("expiresAt", expiresAt);
        data.put("days", EXPIRE_DAYS);
        return data;
    }

    /**
     * 匿名恢复：恢复码 + 另一名 SUPER 的密码（双人）。
     *
     * <p>所有校验都在这里按库里的账号状态做，请求体里没有任何角色字段可信。
     */
    @Transactional
    public void recover(RecoveryRequest req, String ip, String userAgent) {
        assertNotThrottled(ip);
        if (req == null || isBlank(req.code()) || isBlank(req.newPassword())) {
            throw BusinessException.badRequest("请填写完整恢复信息");
        }

        // ① 恢复对象：唯一系统管理员
        SysUser target = userMapper.selectOne(Wrappers.<SysUser>lambdaQuery()
                .eq(SysUser::getUsername, nullToEmpty(req.username()).trim()));
        if (target == null || !"ADMIN".equals(target.getRole())
                || !"SYSTEM".equals(target.getAdminRole())) {
            throw BusinessException.badRequest("恢复对象不存在或不是系统管理员");
        }

        // ② 恢复码：只存哈希、一次性、7 天有效
        String hash = sha256(target.getId() + ":" + nullToEmpty(req.code()).trim().toUpperCase());
        List<RecoveryCode> codes = mapper.selectList(Wrappers.<RecoveryCode>lambdaQuery()
                .eq(RecoveryCode::getAccountId, target.getId())
                .eq(RecoveryCode::getCodeHash, hash)
                .isNull(RecoveryCode::getUsedAt));
        if (codes.isEmpty()) {
            throw BusinessException.badRequest("恢复码不正确或已被使用");
        }
        RecoveryCode code = codes.get(0);
        if (code.getExpiresAt() != null && code.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw BusinessException.badRequest("恢复码已过期，请重新生成");
        }

        // ③ 复核人：另一名启用中的超级管理员，密码必须正确
        SysUser approver = userMapper.selectOne(Wrappers.<SysUser>lambdaQuery()
                .eq(SysUser::getUsername, nullToEmpty(req.approverUsername()).trim()));
        if (approver == null || !"ADMIN".equals(approver.getRole())
                || (approver.getStatus() != null && approver.getStatus() == 0)) {
            throw BusinessException.badRequest("复核管理员账号不存在或不可用");
        }
        if (!"SUPER".equals(approver.getAdminRole())) {
            throw BusinessException.badRequest("复核人必须是超级管理员");
        }
        if (approver.getId().equals(target.getId())) {
            throw BusinessException.badRequest("复核人不能是恢复对象本人");
        }
        if (!passwordEncoder.matches(nullToEmpty(req.approverPassword()), approver.getPassword())) {
            throw BusinessException.badRequest("复核管理员密码不正确");
        }

        // ④ 执行：复用重置密码（内含密码强度校验 + token_version 递增）
        AdminPrincipal actor = new AdminPrincipal(
                approver.getId(), approver.getUsername(), approver.getAdminRole(),
                Set.<AdminPermission>of(), null, false, ip, userAgent, approver.getUserType());
        accountService.resetPasswordDirect(target.getId(), req.newPassword(), actor);
        jdbc.update("UPDATE sys_user SET failed_attempts = 0, locked_until = NULL WHERE id = ?",
                target.getId());
        jdbc.update("UPDATE sys_recovery_code SET used_at = NOW(), used_by = ? WHERE id = ?",
                approver.getId(), code.getId());

        // ⑤ 留痕 + 双告警
        operationLogger.log(actor, "管理员", "RECOVER_SYSTEM", "管理员", target.getUsername(),
                "通过离线恢复码重置系统管理员密码并解除锁定",
                "approver=" + approver.getUsername() + " ip=" + ip + " codeId=" + code.getId(),
                "密码不可用 / 账号锁定", "密码已重置 / 已解锁");
        pushMessage(target.getId(), "【重要】系统管理员密码已被应急恢复重置",
                "你的账号通过离线恢复码重置了密码，所有登录状态已失效。如非本人操作，请立即核查后台操作日志。",
                "/admin/admins");
        pushMessage(approver.getId(), "【重要】你完成了一次系统管理员应急恢复",
                "你作为复核管理员参与了系统管理员密码重置，本次操作已记入审计日志。",
                "/admin/logs");
        log.warn("系统管理员 {} 通过离线恢复码重置密码（复核人 {}，IP {}）",
                target.getUsername(), approver.getUsername(), ip);
    }

    // ------------------------------------------------------------------

    private synchronized void assertNotThrottled(String ip) {
        String key = ip == null ? "unknown" : ip;
        long hour = System.currentTimeMillis() / 3_600_000L;
        int[] state = attempts.computeIfAbsent(key, k -> new int[]{0, (int) hour});
        if (state[1] != (int) hour) {
            state[0] = 0;
            state[1] = (int) hour;
        }
        if (state[0] >= MAX_ATTEMPTS_PER_HOUR) {
            throw BusinessException.tooManyRequests("尝试次数过多，请一小时后再试");
        }
        state[0]++;
    }

    private String block() {
        StringBuilder sb = new StringBuilder(4);
        for (int i = 0; i < 4; i++) {
            sb.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return sb.toString();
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

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String sha256(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
