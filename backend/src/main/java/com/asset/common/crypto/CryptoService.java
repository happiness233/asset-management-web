package com.asset.common.crypto;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 敏感字段加解密（身份证号）。
 *
 * <p>为什么不能明文存：身份证号一旦进库，任何一次拖库、任何导出、任何截图都是永久泄露，
 * 而它不可更换。这里用 AES-GCM（带认证标签，能发现密文被篡改），
 * 每次加密独立随机 IV，密文格式 {@code base64(iv || ciphertext)}。
 *
 * <p>另一个必须做的事：**唯一性校验不能拿密文比**（同一明文每次密文都不同），
 * 所以另存一列 SHA-256 哈希作为"唯一键"。哈希不可逆，泄露也比明文好。
 *
 * <p>密钥来自 {@code app.crypto.secret}，生产必须用环境变量覆盖；
 * 未覆盖时启动日志会告警——开发默认值等于没有加密。
 */
@Component
public class CryptoService {

    private static final Logger log = LoggerFactory.getLogger(CryptoService.class);

    private static final String AES = "AES";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public CryptoService(@Value("${app.crypto.secret:}") String secret) {
        byte[] bytes = normalize(secret);
        if (secret == null || secret.isBlank()) {
            log.warn("app.crypto.secret 未配置，正在使用开发默认密钥加密身份证号。"
                    + "生产环境必须通过 CRYPTO_SECRET 注入，否则等同于未加密");
        }
        this.key = new SecretKeySpec(bytes, AES);
    }

    /** 加密；空值返回 null，避免把 "" 写成密文 */
    public String encrypt(String plain) {
        if (plain == null || plain.isBlank()) return null;
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));

            byte[] out = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(encrypted, 0, out, iv.length, encrypted.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            throw new IllegalStateException("敏感字段加密失败", e);
        }
    }

    /** 解密；失败返回 null（例如历史明文数据），调用方按"取不到明文"处理而不是 500 */
    public String decrypt(String cipherText) {
        if (cipherText == null || cipherText.isBlank()) return null;
        try {
            byte[] all = Base64.getDecoder().decode(cipherText);
            if (all.length <= IV_LENGTH) return null;
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(all, 0, iv, 0, IV_LENGTH);
            byte[] body = new byte[all.length - IV_LENGTH];
            System.arraycopy(all, IV_LENGTH, body, 0, body.length);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(body), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("敏感字段解密失败（可能是历史明文或密钥已更换）");
            return null;
        }
    }

    /** 唯一性校验用：同一明文必然同一哈希 */
    public String hash(String plain) {
        if (plain == null) return null;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(plain.trim().toUpperCase().getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("哈希计算失败", e);
        }
    }

    /** 密钥长度归一化到 16/24/32 字节（AES 只接受这三种） */
    private static byte[] normalize(String secret) {
        String value = (secret == null || secret.isBlank()) ? "dev-only-insecure-crypto-secret" : secret;
        byte[] raw = value.getBytes(StandardCharsets.UTF_8);
        int target = raw.length >= 32 ? 32 : raw.length >= 24 ? 24 : 16;
        byte[] bytes = new byte[target];
        System.arraycopy(raw, 0, bytes, 0, Math.min(raw.length, target));
        return bytes;
    }
}
