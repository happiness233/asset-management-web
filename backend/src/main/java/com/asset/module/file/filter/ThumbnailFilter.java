package com.asset.module.file.filter;

import com.asset.module.file.service.FileUrlSigner;
import com.asset.module.file.service.ThumbnailService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * `?thumb=1` 的缩略图直出。
 *
 * <p>为什么用 Filter 而不是新开接口或新挂静态目录：
 * <ul>
 *   <li>材料地址由 Jackson 序列化器统一签名，签名只覆盖 path —— 前端在原地址后面追加
 *       `thumb=1` 就能复用同一个签名，**不需要任何 VO 新增字段**，也不会漏下发点；</li>
 *   <li>如果换成 `/files/t/**` 静态映射，就得在十几个 VO 里各加一个 thumb 字段，
 *       漏一个就是一次裂图；</li>
 *   <li>签名校验仍在 {@link FileAccessFilter}（更早的 order）完成，这里只负责"换文件"。</li>
 * </ul>
 *
 * <p>缩略图不存在（PDF / WebP / 历史文件 / 生成失败）时**直接放行**，由静态映射返回原图：
 * 降级成慢一点，而不是裂图。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 25)
public class ThumbnailFilter extends OncePerRequestFilter {

    private final ThumbnailService thumbnails;
    private final String urlPrefix;

    public ThumbnailFilter(ThumbnailService thumbnails, FileUrlSigner signer) {
        this.thumbnails = thumbnails;
        this.urlPrefix = signer.urlPrefix();
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain chain) throws ServletException, IOException {
        String uri = request.getRequestURI();
        boolean wanted = "1".equals(request.getParameter("thumb"))
                || "true".equalsIgnoreCase(request.getParameter("thumb"));
        if (!wanted || !"GET".equalsIgnoreCase(request.getMethod()) || !uri.startsWith(urlPrefix + "/")) {
            chain.doFilter(request, response);
            return;
        }
        String key = uri.substring(urlPrefix.length() + 1);
        Path thumb = thumbnails.resolve(key);
        if (thumb == null || !Files.isRegularFile(thumb)) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("image/jpeg");
        // 缩略图内容由 UUID 决定、重建会生成同内容文件，可以放心长缓存
        response.setHeader("Cache-Control", "public, max-age=86400");
        response.setContentLengthLong(Files.size(thumb));
        Files.copy(thumb, response.getOutputStream());
    }
}
