package com.asset.module.sms.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.sms.dto.SmsDtos;
import com.asset.module.sms.entity.SmsCode;
import com.asset.module.sms.mapper.SmsCodeMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 短信验证码的生成、频控、校验与消费（v5.99）。
 *
 * <p><b>本期默认锁定</b>：{@link SmsSender#configured()} 为 false 时，发送接口直接
 * 抛一条人话（原因来自配置），前端也据 {@code GET /api/auth/sms/channel} 把入口锁住。
 * 这样"接上通信接口"只是改配置的事，不需要改业务代码；没接之前也不会让人点了没反应。
 *
 * <p>三层频控，缺一层都能被脚本刷爆短信费：
 * <ol>
 *   <li><b>冷却</b>：同手机号同场景 {@code resendSeconds}（默认 60 秒）内不能重复发；</li>
 *   <li><b>日限</b>：同手机号 24 小时内最多 {@code daily-limit} 条；</li>
 *   <li><b>IP</b>：匿名接口由 {@code AnonRateLimitFilter} 按 IP+路径 60 次/分兜底。</li>
 * </ol>
 *
 * <p>验证码只存 SHA-256，不存明文；错 5 次直接作废，过期 5 分钟。
 */
@Service
public class SmsCodeService {

    private static final Logger log = LoggerFactory.getLogger(SmsCodeService.class);

    private static final Set<String> SCENES = Set.of(
            SmsCode.REGISTER, SmsCode.LOGIN, SmsCode.RESET_PASSWORD, SmsCode.BIND_PHONE,
            SmsCode.CHANGE_PASSWORD);
    private static final int MAX_ATTEMPTS = 5;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SmsCodeMapper mapper;
    private final SmsSender sender;
    private final int codeMinutes;
    private final int resendSeconds;
    private final int dailyLimit;

    public SmsCodeService(SmsCodeMapper mapper,
                          SmsSender sender,
                          @Value("${app.sms.code-minutes:5}") int codeMinutes,
                          @Value("${app.sms.resend-seconds:60}") int resendSeconds,
                          @Value("${app.sms.daily-limit:10}") int dailyLimit) {
        this.mapper = mapper;
        this.sender = sender;
        this.codeMinutes = Math.max(1, codeMinutes);
        this.resendSeconds = Math.max(30, resendSeconds);
        this.dailyLimit = Math.max(1, dailyLimit);
    }

    /** 通道状态：前端据此锁定入口并展示原因 */
    public SmsDtos.ChannelVO channel() {
        boolean ok = sender.configured();
        return new SmsDtos.ChannelVO(ok, sender.provider(), ok ? null : sender.disabledReason(),
                codeMinutes, resendSeconds);
    }

    /**
     * 发送验证码。
     *
     * <p>不加事务：调外部通道可能耗时数秒，把数据库连接一起占着没必要。
     * 先落库、再发送，发送失败就把那条记录删掉——否则会留下一个用户永远收不到、
     * 但库里却"可用"的验证码。
     */
    public SmsDtos.SendResult send(String rawPhone, String rawScene, String ip) {
        String phone = normalizePhone(rawPhone);
        String scene = normalizeScene(rawScene);

        // 未接通道时不要生成验证码：既发不出去，又会让日志/库里多一堆垃圾
        if (!sender.configured()) {
            throw BusinessException.badRequest(sender.disabledReason());
        }

        LocalDateTime now = LocalDateTime.now();
        // 冷却：以"发送时间"为准，而不是过期时间——验证码还没过期不代表用户能连点
        Long recent = mapper.selectCount(Wrappers.<SmsCode>lambdaQuery()
                .eq(SmsCode::getPhone, phone)
                .eq(SmsCode::getScene, scene)
                .ge(SmsCode::getCreatedAt, now.minusSeconds(resendSeconds)));
        if (recent != null && recent > 0) {
            throw BusinessException.tooManyRequests("验证码已发送，请 " + resendSeconds + " 秒后再试");
        }

        Long today = mapper.selectCount(Wrappers.<SmsCode>lambdaQuery()
                .eq(SmsCode::getPhone, phone)
                .ge(SmsCode::getCreatedAt, LocalDate.now().atStartOfDay()));
        if (today != null && today >= dailyLimit) {
            throw BusinessException.tooManyRequests("该手机号今日获取验证码次数已达上限（" + dailyLimit + " 条），请明天再试");
        }

        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        SmsCode row = new SmsCode();
        row.setPhone(phone);
        row.setScene(scene);
        row.setCode(hash(phone, scene, code));
        row.setUsed(0);
        row.setAttempts(0);
        row.setExpireAt(now.plusMinutes(codeMinutes));
        row.setIp(ip);
        mapper.insert(row);

        try {
            sender.send(phone, code, scene, codeMinutes);
        } catch (RuntimeException e) {
            // 没发出去就不该留下可用的验证码
            mapper.deleteById(row.getId());
            throw e;
        }
        log.info("短信验证码已下发：scene={}，手机号 {}", scene, mask(phone));
        return new SmsDtos.SendResult(true, codeMinutes * 60, resendSeconds,
                "验证码已发送，请注意查收");
    }

    /**
     * 校验验证码（**不消费**）。
     *
     * <p>登录/注册这类"先校验、后提交"的流程用这个；真正提交业务时再调 {@link #consume}，
     * 否则用户输错一个别的字段，验证码就先没了，还得重新收。
     */
    public SmsDtos.VerifyResult verify(String rawPhone, String rawScene, String rawCode) {
        String phone = normalizePhone(rawPhone);
        String scene = normalizeScene(rawScene);
        String code = rawCode == null ? "" : rawCode.trim();

        SmsCode row = latestAvailable(phone, scene);
        if (row == null) {
            return new SmsDtos.VerifyResult(false, "请先获取验证码");
        }
        if (row.getExpireAt() == null || row.getExpireAt().isBefore(LocalDateTime.now())) {
            return new SmsDtos.VerifyResult(false, "验证码已过期，请重新获取");
        }
        int attempts = row.getAttempts() == null ? 0 : row.getAttempts();
        if (attempts >= MAX_ATTEMPTS) {
            return new SmsDtos.VerifyResult(false, "错误次数过多，请重新获取验证码");
        }
        if (!code.matches("\\d{6}") || !hash(phone, scene, code).equals(row.getCode())) {
            int next = attempts + 1;
            var update = Wrappers.<SmsCode>lambdaUpdate()
                    .eq(SmsCode::getId, row.getId())
                    .set(SmsCode::getAttempts, next);
            if (next >= MAX_ATTEMPTS) {
                // 作废而不是删除：留着能看出"这个号刚被猜过 5 次"
                update.set(SmsCode::getUsed, 1);
            }
            mapper.update(null, update);
            return new SmsDtos.VerifyResult(false,
                    next >= MAX_ATTEMPTS ? "错误次数过多，请重新获取验证码"
                            : "验证码不正确，还可尝试 " + (MAX_ATTEMPTS - next) + " 次");
        }
        return new SmsDtos.VerifyResult(true, "验证通过");
    }

    /**
     * 消费验证码：业务提交成功后调用，防止同一个码被重复使用。
     *
     * @return 是否消费成功（码不对/已用过返回 false，调用方应中止业务）
     */
    public boolean consume(String rawPhone, String rawScene, String rawCode) {
        SmsDtos.VerifyResult result = verify(rawPhone, rawScene, rawCode);
        if (!result.valid()) return false;
        mapper.update(null, Wrappers.<SmsCode>lambdaUpdate()
                .eq(SmsCode::getPhone, normalizePhone(rawPhone))
                .eq(SmsCode::getScene, normalizeScene(rawScene))
                .eq(SmsCode::getUsed, 0)
                .set(SmsCode::getUsed, 1));
        return true;
    }

    /** 清理长期无用的验证码（定时任务调用；发送时也会顺手清这个号的过期记录） */
    public int purgeExpired() {
        int removed = mapper.delete(Wrappers.<SmsCode>lambdaQuery()
                .lt(SmsCode::getExpireAt, LocalDateTime.now().minusDays(1)));
        if (removed > 0) {
            log.info("清理过期短信验证码 {} 条", removed);
        }
        return removed;
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    private SmsCode latestAvailable(String phone, String scene) {
        List<SmsCode> rows = mapper.selectList(Wrappers.<SmsCode>lambdaQuery()
                .eq(SmsCode::getPhone, phone)
                .eq(SmsCode::getScene, scene)
                .eq(SmsCode::getUsed, 0)
                .orderByDesc(SmsCode::getId)
                .last("LIMIT 1"));
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static String normalizePhone(String raw) {
        String phone = raw == null ? "" : raw.trim();
        if (!phone.matches("1[3-9]\\d{9}")) {
            throw BusinessException.badRequest("手机号格式不正确");
        }
        return phone;
    }

    private static String normalizeScene(String raw) {
        String scene = raw == null || raw.isBlank() ? SmsCode.REGISTER : raw.trim().toUpperCase();
        if (!SCENES.contains(scene)) {
            throw BusinessException.badRequest("不支持的验证码场景");
        }
        return scene;
    }

    /** 只存哈希：库里看不到任何明文验证码 */
    static String hash(String phone, String scene, String code) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest((phone + ":" + scene + ":" + code).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static String mask(String phone) {
        if (phone == null || phone.length() != 11) return phone;
        return phone.substring(0, 3) + "****" + phone.substring(7);
    }
}
