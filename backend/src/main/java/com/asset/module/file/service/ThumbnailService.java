package com.asset.module.file.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;

/**
 * 图片缩略图。
 *
 * <p>为什么需要：证件照、门头照、产权证扫描件普遍 1~4MB，而审核抽屉里的
 * 材料位只有 120px 宽、资产卡片封面只有 200px。直接加载原图等于用 3MB 传一张缩略图，
 * 一个列表页十张图就是几十 MB。
 *
 * <p>实现口径：
 * <ul>
 *   <li><b>原图不动</b>：缩略图另存 `<upload.path>/thumb/yyyy/MM/uuid.jpg`，业务表里的地址、
 *       签名规则、详情下发逻辑全部不用改；</li>
 *   <li><b>按需降级</b>：只处理 ImageIO 能解的图片（jpg/png/bmp/gif），WebP 在 JDK 17 默认无解码器、
 *       PDF 没有渲染库 —— 这些文件不生成缩略图，前端拿不到就走原图，不会裂图；</li>
 *   <li><b>失败不阻断上传</b>：缩略图是体验优化，生成失败只告警。为此宁可少一张缩略图，
 *       也不能让用户的材料传不上去。</li>
 * </ul>
 */
@Service
public class ThumbnailService {

    private static final Logger log = LoggerFactory.getLogger(ThumbnailService.class);

    /** 能生成缩略图的扩展名（ImageIO 默认解码器覆盖的范围） */
    private static final Set<String> SUPPORTED = Set.of("jpg", "jpeg", "png", "bmp", "gif");
    private static final float JPEG_QUALITY = 0.82f;

    private final Path root;
    private final Path thumbRoot;
    private final int maxPx;

    public ThumbnailService(@Value("${app.upload.path}") String uploadPath,
                            @Value("${app.upload.thumb-max-px:640}") int maxPx) {
        this.root = Paths.get(uploadPath).toAbsolutePath().normalize();
        this.thumbRoot = root.resolve("thumb");
        this.maxPx = Math.max(64, maxPx);
    }

    public boolean supports(String ext) {
        return ext != null && SUPPORTED.contains(ext.toLowerCase(Locale.ROOT));
    }

    /**
     * 生成缩略图。
     *
     * @param original 原图磁盘路径
     * @param key      存储键 `yyyy/MM/uuid.ext`
     * @return 成功返回缩略图相对键 `yyyy/MM/uuid.jpg`，失败或不支持返回 null
     */
    public String generate(Path original, String key) {
        if (!supports(extensionOf(key))) return null;
        String thumbKey = stripExtension(key) + ".jpg";
        Path target = thumbRoot.resolve(thumbKey).normalize();
        if (!target.startsWith(thumbRoot)) return null;
        try {
            BufferedImage source = ImageIO.read(original.toFile());
            if (source == null) {
                log.debug("无法解码图片，跳过缩略图：{}", key);
                return null;
            }
            BufferedImage scaled = scale(source);
            Files.createDirectories(target.getParent());
            writeJpeg(scaled, target);
            return thumbKey;
        } catch (IOException | RuntimeException e) {
            log.warn("生成缩略图失败（不影响上传）：{} - {}", key, e.toString());
            return null;
        }
    }

    /**
     * 由请求路径推出缩略图位置（供 {@code /files/**?thumb=1} 使用）。
     *
     * @param key 形如 `2026/11/uuid.png`；不支持的类型返回 null
     */
    public Path resolve(String key) {
        if (key == null || key.isBlank()) return null;
        String normalized = key.replace('\\', '/');
        if (normalized.contains("..")) return null;
        if (!supports(extensionOf(normalized))) return null;
        Path path = thumbRoot.resolve(stripExtension(normalized) + ".jpg").normalize();
        return path.startsWith(thumbRoot) ? path : null;
    }

    public Path root() {
        return root;
    }

    public Path thumbRoot() {
        return thumbRoot;
    }

    /** 等比缩放到长边不超过 maxPx；原图本身更小就不放大（放大只会变糊还更占字节） */
    private BufferedImage scale(BufferedImage source) {
        int w = source.getWidth();
        int h = source.getHeight();
        int longSide = Math.max(w, h);
        if (longSide <= maxPx) {
            // 仍然转成 JPEG：PNG 截图动辄 1MB，转 JPEG 后通常只有几十 KB
            return flatten(source, w, h);
        }
        double ratio = (double) maxPx / longSide;
        int tw = Math.max(1, (int) Math.round(w * ratio));
        int th = Math.max(1, (int) Math.round(h * ratio));
        BufferedImage target = new BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = target.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            // PNG 的透明区域转 JPEG 会变黑，统一铺白底（证件/合同底本就是白的）
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, tw, th);
            g.drawImage(source, 0, 0, tw, th, null);
        } finally {
            g.dispose();
        }
        return target;
    }

    private BufferedImage flatten(BufferedImage source, int w, int h) {
        BufferedImage target = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = target.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, w, h);
            g.drawImage(source, 0, 0, null);
        } finally {
            g.dispose();
        }
        return target;
    }

    private void writeJpeg(BufferedImage image, Path target) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
        if (!writers.hasNext()) throw new IOException("没有可用的 JPEG 编码器");
        ImageWriter writer = writers.next();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(target.toFile())) {
            writer.setOutput(out);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(JPEG_QUALITY);
            }
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
    }

    private String extensionOf(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(0, dot);
    }
}
