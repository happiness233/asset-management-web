package com.asset.module.auth.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 管理员动态口令的**一次性备用恢复码**。
 *
 * <p>解决什么：TOTP 绑定之后，手机丢了/换机没导出，人就彻底进不了后台；而
 * "允许管理员给他人重置动态口令"这类接口等于给绕过二次验证开后门（先把别人的
 * 密钥重置成自己知道的，再拿它过校验）。恢复码是行业通行解：绑定成功时一次性
 * 给出 8 个，只存哈希，每个只能用一次，用掉一个少一个。
 *
 * <p>三条口径：
 * <ul>
 *   <li><b>只存哈希</b>：`sha256(accountId:code)`。加 accountId 是为了让不同账号的
 *       同一个码不撞库（虽然概率极低，但哈希复用会让"撞库"变成横向的）；</li>
 *   <li><b>生成即作废旧码</b>：重新生成时先把未使用的删掉，避免旧纸条永远有效；</li>
 *   <li><b>用掉即作废</b>：条件更新 `used_at IS NULL`，并发下只有一个请求能成功，
 *       不会出现"同一个码被两个人同时用掉"。</li>
 * </ul>
 *
 * <p>为什么用 JdbcTemplate 而不是实体：这张表是"只追加 + 条件更新"的窄用途，
 * 建一套 CRUD 反而给人机会去改历史记录；审计类数据的写法沿用 `AdminOperationLogger` 的思路。
 */
@Service
public class MfaRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(MfaRecoveryService.class);

    /** 去掉易混淆字符（0/O、1/I/L），人工抄写场景这点很重要 */
    private static final char[] ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789".toCharArray();
    /** 每次生成的数量：够用且不至于抄到崩溃 */
    public static final int BATCH_SIZE = 8;
    private static final int CODE_LENGTH = 8;
    private static final String FORMAT_HINT = "XXXX-XXXX";

    private final JdbcTemplate jdbc;
    private final SecureRandom random = new SecureRandom();

    public MfaRecoveryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 重新生成一批恢复码（作废该账号所有未使用的旧码）。
     *
     * @return 明文码列表，**只在此刻返回一次**，之后库里只有哈希
     */
    @Transactional
    public List<String> regenerate(Long accountId) {
        jdbc.update("DELETE FROM sys_mfa_recovery_code WHERE account_id = ? AND used_at IS NULL",
                accountId);
        List<String> codes = new ArrayList<>(BATCH_SIZE);
        for (int i = 0; i < BATCH_SIZE; i++) {
            String code = randomCode();
            jdbc.update("INSERT INTO sys_mfa_recovery_code (account_id, code_hash) VALUES (?, ?)",
                    accountId, hash(accountId, code));
            codes.add(code);
        }
        log.info("账号 {} 重新生成 {} 个动态口令恢复码", accountId, BATCH_SIZE);
        return codes;
    }

    /**
     * 消费一个恢复码。
     *
     * @return true 表示校验通过且已作废；false 表示不存在、已用过或不属于该账号
     */
    public boolean consume(Long accountId, String code, String ip) {
        String normalized = normalize(code);
        if (normalized == null) return false;
        int updated = jdbc.update(
                "UPDATE sys_mfa_recovery_code SET used_at = NOW(), used_ip = ?"
                        + " WHERE account_id = ? AND code_hash = ? AND used_at IS NULL",
                ip == null ? null : (ip.length() > 64 ? ip.substring(0, 64) : ip),
                accountId, hash(accountId, normalized));
        return updated == 1;
    }

    /** 清空某账号的全部恢复码（解绑动态口令时调用，否则旁路仍然有效） */
    public void clear(Long accountId) {
        jdbc.update("DELETE FROM sys_mfa_recovery_code WHERE account_id = ?", accountId);
    }

    /** 剩余可用数量（页面展示"还剩几个"，用完了要提示重新生成） */
    public int remaining(Long accountId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_mfa_recovery_code WHERE account_id = ? AND used_at IS NULL",
                Integer.class, accountId);
        return count == null ? 0 : count;
    }

    /** 判断输入是否"像恢复码"：6 位纯数字走 TOTP，其它按恢复码处理 */
    public static boolean looksLikeTotp(String code) {
        return code != null && code.trim().matches("\\d{6}");
    }

    public static String formatHint() {
        return FORMAT_HINT;
    }

    /**
     * 生成一个恢复码：8 位、四四分组（`ABCD-EFGH`），人工抄写不容易漏字符。
     */
    private String randomCode() {
        StringBuilder sb = new StringBuilder(CODE_LENGTH + 1);
        for (int i = 0; i < CODE_LENGTH; i++) {
            if (i == 4) sb.append('-');
            sb.append(ALPHABET[random.nextInt(ALPHABET.length)]);
        }
        return sb.toString();
    }

    /** 去掉分隔符统一大写，避免用户按小写或带空格输入被拒 */
    private String normalize(String code) {
        if (code == null) return null;
        String cleaned = code.replace("-", "").replace(" ", "").trim().toUpperCase(Locale.ROOT);
        return cleaned.length() == CODE_LENGTH ? cleaned : null;
    }

    private String hash(Long accountId, String code) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] out = digest.digest((accountId + ":" + normalize(code)).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(out);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
