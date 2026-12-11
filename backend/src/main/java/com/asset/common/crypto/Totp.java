package com.asset.common.crypto;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.Locale;

/**
 * TOTP（RFC 6238）实现：6 位、30 秒一步、HMAC-SHA1，与常见身份验证器（Google / Microsoft / 1Password）兼容。
 *
 * <p>为什么自己写：只为了一段 30 行的算法引入一整个 OTP 依赖不值得，而且依赖里往往还带二维码库、
 * 又一层需要审计的传递依赖。算法本身是公开标准，测试向量可验证。
 *
 * <p>**校验窗口 ±1 步**（共 90 秒）：只允许当前步会因手机与服务器时钟差几秒就永久失败；
 * 放宽太多（±5）等于把 6 位码的可猜测空间放大 11 倍。
 */
public final class Totp {

    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final int STEP_SECONDS = 30;
    private static final int DIGITS = 6;
    private static final int SECRET_BYTES = 20;

    private Totp() {
    }

    /** 生成 160 位随机密钥（Base32，适合手输与 otpauth URI） */
    public static String generateSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        new SecureRandom().nextBytes(bytes);
        return base32Encode(bytes);
    }

    /** 当前时间片验证码（供测试与排障使用，正常流程不需要） */
    public static String codeAt(String secret, long epochSeconds) {
        long counter = epochSeconds / STEP_SECONDS;
        byte[] hash = hmac(secret, counter);
        int offset = hash[hash.length - 1] & 0x0F;
        int binary = ((hash[offset] & 0x7F) << 24)
                | ((hash[offset + 1] & 0xFF) << 16)
                | ((hash[offset + 2] & 0xFF) << 8)
                | (hash[offset + 3] & 0xFF);
        int otp = binary % (int) Math.pow(10, DIGITS);
        return String.format("%0" + DIGITS + "d", otp);
    }

    /**
     * 校验验证码（允许前后各一个时间片）。
     *
     * @param secret Base32 密钥
     * @param code   用户输入的 6 位数字
     */
    public static boolean verify(String secret, String code) {
        if (secret == null || secret.isBlank() || code == null) return false;
        String input = code.replaceAll("\\s", "").trim();
        if (!input.matches("\\d{" + DIGITS + "}")) return false;
        long now = System.currentTimeMillis() / 1000;
        for (int offset = -1; offset <= 1; offset++) {
            String expected = codeAt(secret, now + (long) offset * STEP_SECONDS);
            if (constantTimeEquals(expected, input)) return true;
        }
        return false;
    }

    /** otpauth URI：身份验证器扫码/手输都用它，服务端不生成二维码图片 */
    public static String otpauthUri(String issuer, String account, String secret) {
        String label = urlEncode(issuer + ":" + account);
        return "otpauth://totp/" + label
                + "?secret=" + secret
                + "&issuer=" + urlEncode(issuer)
                + "&algorithm=SHA1&digits=" + DIGITS + "&period=" + STEP_SECONDS;
    }

    // ------------------------------------------------------------------

    private static byte[] hmac(String secret, long counter) {
        try {
            byte[] key = base32Decode(secret);
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            return mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array());
        } catch (Exception e) {
            throw new IllegalStateException("TOTP 计算失败", e);
        }
    }

    /** 固定时间比较：避免按字符提前返回带来的时间侧信道（6 位码虽小，习惯要养） */
    private static boolean constantTimeEquals(String a, String b) {
        if (a.length() != b.length()) return false;
        int diff = 0;
        for (int i = 0; i < a.length(); i++) diff |= a.charAt(i) ^ b.charAt(i);
        return diff == 0;
    }

    static String base32Encode(byte[] data) {
        StringBuilder sb = new StringBuilder();
        int buffer = 0;
        int bitsLeft = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xFF);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                sb.append(ALPHABET.charAt((buffer >> (bitsLeft - 5)) & 0x1F));
                bitsLeft -= 5;
            }
        }
        if (bitsLeft > 0) {
            sb.append(ALPHABET.charAt((buffer << (5 - bitsLeft)) & 0x1F));
        }
        return sb.toString();
    }

    static byte[] base32Decode(String input) {
        String s = input.replace("=", "").replace(" ", "").toUpperCase(Locale.ROOT);
        int buffer = 0;
        int bitsLeft = 0;
        byte[] out = new byte[s.length() * 5 / 8];
        int idx = 0;
        for (char c : s.toCharArray()) {
            int val = ALPHABET.indexOf(c);
            if (val < 0) throw new IllegalArgumentException("非法的 Base32 字符：" + c);
            buffer = (buffer << 5) | val;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                out[idx++] = (byte) ((buffer >> (bitsLeft - 8)) & 0xFF);
                bitsLeft -= 8;
            }
        }
        return out;
    }

    private static String urlEncode(String s) {
        return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8);
    }
}
