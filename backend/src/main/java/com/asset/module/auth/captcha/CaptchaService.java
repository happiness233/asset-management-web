package com.asset.module.auth.captcha;

import com.asset.common.cache.CacheStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;

/**
 * 图形验证码（注册防机器注册 / 防批量刷接口）。
 *
 * <p><b>答案永不出服务端</b>：前端只拿到 {@code id} + 图片，字符只存在这里。
 * 前端不得把答案写进 DOM（见 docs/06 A7/A8）。
 *
 * <p>三条使用规则：
 * <ol>
 *   <li><b>一次性</b>：注册提交成功即销毁，同一 id 不能复用；</li>
 *   <li><b>限次</b>：同一张图最多试 {@value #MAX_ATTEMPTS} 次，超过即失效，
 *       避免用同一张图穷举 4 位字符；</li>
 *   <li><b>限时</b>：{@value #EXPIRE_MINUTES} 分钟过期。</li>
 * </ol>
 *
 * <p>答案存在 {@link CacheStore}：默认单机内存，`app.cache.mode=redis` 时多实例共享，
 * 否则请求落到另一台机器就会「验证码已失效」。
 */
@Service
public class CaptchaService {

    private static final Logger log = LoggerFactory.getLogger(CaptchaService.class);

    /** 字符集刻意去掉易混淆的 0/O/1/I/L */
    private static final char[] CHARS = "ABCDEFGHJKMNPQRSTUVWXY23456789".toCharArray();
    private static final int CODE_LENGTH = 4;
    private static final int EXPIRE_MINUTES = 5;
    private static final int MAX_ATTEMPTS = 5;
    /** 缓存键前缀：与限流、空闲计时的键空间隔开 */
    private static final String KEY_PREFIX = "captcha:";

    private final SecureRandom random = new SecureRandom();
    private final CacheStore cacheStore;

    public CaptchaService(CacheStore cacheStore) {
        this.cacheStore = cacheStore;
    }

    /**
     * 一条验证码的状态，序列化成 `code|attempts|expireAtMillis` 存字符串。
     *
     * <p>为什么不用对象序列化：Redis 里存可读字符串，出问题时 `GET` 一下就能看懂，
     * 也不用给缓存层引入 JSON 依赖。
     */
    private record Entry(String code, int attempts, long expireAt) {
        String encode() {
            return code + "|" + attempts + "|" + expireAt;
        }

        static Entry decode(String raw) {
            String[] parts = raw.split("\\|");
            if (parts.length != 3) return null;
            try {
                return new Entry(parts[0], Integer.parseInt(parts[1]), Long.parseLong(parts[2]));
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    /**
     * 生成一张新验证码。
     *
     * @return id + 可直接放进 {@code <img src>} 的 data URL
     */
    public Issued issue() {
        String id = randomId();
        String code = randomCode();
        long expireAt = System.currentTimeMillis() + EXPIRE_MINUTES * 60_000L;
        // 存大写：校验时不区分大小写
        save(id, new Entry(code, 0, expireAt));
        return new Issued(id, render(code), EXPIRE_MINUTES * 60);
    }

    /**
     * 只校验、不销毁（供前端失焦时的即时校验）。
     *
     * <p>为什么允许「不销毁」的独立校验：注册表单在失焦时就要告诉用户输错了，
     * 若此时就销毁，用户改一个字就得重新看图。真正销毁放在 {@link #consume}。
     *
     * @return {@code null} 表示通过；否则是给用户看的中文原因
     */
    public String check(String id, String input) {
        Entry entry = load(id);
        if (entry == null) {
            return "图形验证码已失效，请点击图片刷新";
        }
        if (System.currentTimeMillis() > entry.expireAt()) {
            cacheStore.delete(KEY_PREFIX + id);
            return "图形验证码已过期，请点击图片刷新";
        }
        if (entry.attempts() >= MAX_ATTEMPTS) {
            cacheStore.delete(KEY_PREFIX + id);
            return "错误次数过多，请点击图片刷新";
        }
        if (!entry.code().equalsIgnoreCase(input == null ? "" : input.trim())) {
            // 失败次数也要跨实例共享，否则刷接口的人轮流打两台机器就等于额度翻倍
            save(id, new Entry(entry.code(), entry.attempts() + 1, entry.expireAt()));
            return "图形验证码不正确";
        }
        return null;
    }

    /**
     * 校验并**销毁**（注册/找回密码等真正的提交动作调用）。
     *
     * <p>即使校验通过也立即删除：一次一码，防止同一张图被重放。
     */
    public String consume(String id, String input) {
        String error = check(id, input);
        // 无论对错都销毁：一次性，防重放；错误也删是避免被同一张图反复穷举
        if (id != null) cacheStore.delete(KEY_PREFIX + id);
        return error;
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    private String randomCode() {
        StringBuilder sb = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            sb.append(CHARS[random.nextInt(CHARS.length)]);
        }
        return sb.toString();
    }

    /** 32 位十六进制随机 id：不可枚举，避免按 id 猜别人正在用的验证码 */
    private String randomId() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private Entry load(String id) {
        if (id == null || id.isBlank()) return null;
        return cacheStore.get(KEY_PREFIX + id).map(Entry::decode).orElse(null);
    }

    /** 保存时按「剩余有效期」续 TTL：失败次数增加不能把 5 分钟窗口顺延成无限 */
    private void save(String id, Entry entry) {
        long ttlMillis = Math.max(1_000L, entry.expireAt() - System.currentTimeMillis());
        cacheStore.set(KEY_PREFIX + id, entry.encode(), Duration.ofMillis(ttlMillis));
    }

    /** 渲染 PNG；无图形环境时降级为 SVG，保证接口永远可用而不是 500 */
    private String render(String code) {
        try {
            return renderPng(code);
        } catch (Throwable t) {
            log.warn("PNG 验证码渲染失败，降级为 SVG：{}", t.toString());
            return renderSvg(code);
        }
    }

    private String renderPng(String code) throws Exception {
        int width = 120;
        int height = 40;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new Color(241, 245, 249));
            g.fillRect(0, 0, width, height);

            // 干扰线
            g.setStroke(new BasicStroke(1f));
            for (int i = 0; i < 3; i++) {
                g.setColor(new Color(203, 213, 225));
                g.drawLine(random.nextInt(width), random.nextInt(height),
                        random.nextInt(width), random.nextInt(height));
            }
            // 噪点
            for (int i = 0; i < 40; i++) {
                g.setColor(new Color(148, 163, 184));
                g.fillRect(random.nextInt(width), random.nextInt(height), 1, 1);
            }

            Color[] palette = {
                    new Color(29, 78, 216), new Color(15, 118, 110),
                    new Color(180, 83, 9), new Color(157, 23, 77)
            };
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 26));
            for (int i = 0; i < code.length(); i++) {
                double angle = Math.toRadians(random.nextInt(31) - 15);
                int x = 14 + i * 27;
                int y = 29;
                g.setColor(palette[random.nextInt(palette.length)]);
                g.rotate(angle, x + 8, y - 8);
                g.drawString(String.valueOf(code.charAt(i)), x, y);
                g.rotate(-angle, x + 8, y - 8);
            }
        } finally {
            g.dispose();
        }
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", out);
            return "data:image/png;base64,"
                    + Base64.getEncoder().encodeToString(out.toByteArray());
        }
    }

    /** 兜底：纯文本 SVG（字符已做随机倾斜），不依赖字体渲染 */
    private String renderSvg(String code) {
        StringBuilder sb = new StringBuilder();
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"120\" height=\"40\">")
                .append("<rect width=\"120\" height=\"40\" fill=\"#f1f5f9\"/>");
        for (int i = 0; i < 3; i++) {
            sb.append("<line x1=\"").append(random.nextInt(120)).append("\" y1=\"")
                    .append(random.nextInt(40)).append("\" x2=\"").append(random.nextInt(120))
                    .append("\" y2=\"").append(random.nextInt(40))
                    .append("\" stroke=\"#cbd5e1\"/>");
        }
        for (int i = 0; i < code.length(); i++) {
            int x = 18 + i * 27;
            int rotate = random.nextInt(31) - 15;
            sb.append("<text x=\"").append(x).append("\" y=\"29\" fill=\"#1d4ed8\"")
                    .append(" font-family=\"monospace\" font-size=\"24\" font-weight=\"bold\"")
                    .append(" transform=\"rotate(").append(rotate).append(' ').append(x).append(" 20)\">")
                    .append(code.charAt(i)).append("</text>");
        }
        sb.append("</svg>");
        return "data:image/svg+xml;base64,"
                + Base64.getEncoder().encodeToString(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** 已签发的验证码 */
    public record Issued(String id, String image, int expireSeconds) {
    }

}
