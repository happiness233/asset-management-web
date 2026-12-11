package com.asset.module.file.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * 材料链接签名（HMAC-SHA256 + 过期时间）。
 *
 * <p>为什么需要：{@code /files/**} 是匿名静态映射，{@code <img src>} 没法带 Authorization 头，
 * 之前只能靠 UUID 不可猜 + 材料地址只在详情下发。签名 URL 把「不可猜」升级成
 * 「有期限、可撤销（换密钥即全部失效）」，且**不改前端**：URL 只是多了 query 参数，
 * {@code <img src>} / PDF 预览照常加载。
 *
 * <p>签名覆盖整个文件 path + exp，换文件、改过期时间都会让签名失效。
 * 密钥复用 {@code app.jwt.secret}（已有环境变量），生产建议换成独立密钥。
 */
@Component
public class FileUrlSigner {

    private final boolean enabled;
    private final long ttlMillis;
    private final byte[] secret;
    private final String urlPrefix;

    public FileUrlSigner(
            @Value("${app.upload.signed-url.enabled:true}") boolean enabled,
            @Value("${app.upload.signed-url.ttl-minutes:30}") long ttlMinutes,
            @Value("${app.jwt.secret}") String secret,
            @Value("${app.upload.url-prefix:/files}") String urlPrefix) {
        this.enabled = enabled;
        this.ttlMillis = Math.max(1, ttlMinutes) * 60_000L;
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.urlPrefix = urlPrefix.endsWith("/") ? urlPrefix.substring(0, urlPrefix.length() - 1) : urlPrefix;
    }

    public boolean enabled() {
        return enabled;
    }

    public String urlPrefix() {
        return urlPrefix;
    }

    /** 只给 {@code /files/...} 开头的字符串签名；已经带 sig 的不重复签 */
    public String signIfFileUrl(String value) {
        if (!enabled || value == null || value.isBlank()) return value;
        if (!value.startsWith(urlPrefix + "/")) return value;
        if (value.contains("sig=")) return value;

        int query = value.indexOf('?');
        String path = query >= 0 ? value.substring(0, query) : value;
        long exp = System.currentTimeMillis() + ttlMillis;
        String sig = hmac(path + "|" + exp);
        return value + (query >= 0 ? "&" : "?") + "exp=" + exp + "&sig=" + sig;
    }

    /** 校验静态资源请求的签名；开关关闭时恒为 true */
    public boolean verify(String path, String exp, String sig) {
        if (!enabled) return true;
        if (exp == null || sig == null) return false;
        try {
            long expiresAt = Long.parseLong(exp);
            if (System.currentTimeMillis() > expiresAt) return false;
            String expect = hmac(path + "|" + expiresAt);
            return MessageDigest.isEqual(expect.getBytes(StandardCharsets.UTF_8),
                    sig.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }

    private String hmac(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 不可用", e);
        }
    }
}
