package com.asset.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Paths;

/**
 * 上传文件的静态访问映射：`/files/**` → `app.upload.path`。
 *
 * <p>为什么用静态映射而不是"下载接口"：审核抽屉、资产卡片、PDF 预览都用 `<img src>` / `<embed>`
 * 直接加载，走接口就得在每个 `<img>` 前先 fetch 成 blob URL，页面代码会脏得没法维护。
 * 文件名本身是 UUID（不可猜），且材料地址只在详情接口下发、列表不返回。
 *
 * <p>安全上要守住两条：① 路径固定在本地上传根目录，`../` 穿越由 Spring 的路径校验拦住；
 * ② 只映射这个前缀，不要把整个磁盘目录暴露成静态资源。
 */
@Configuration
public class UploadResourceConfig implements WebMvcConfigurer {

    private final String uploadPath;
    private final String urlPrefix;

    public UploadResourceConfig(@Value("${app.upload.path}") String uploadPath,
                                @Value("${app.upload.url-prefix:/files}") String urlPrefix) {
        this.uploadPath = uploadPath;
        this.urlPrefix = urlPrefix.endsWith("/") ? urlPrefix.substring(0, urlPrefix.length() - 1) : urlPrefix;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        String location = Paths.get(uploadPath).toAbsolutePath().normalize().toUri().toString();
        if (!location.endsWith("/")) location = location + "/";
        registry.addResourceHandler(urlPrefix + "/**")
                .addResourceLocations(location)
                // 文件内容不可变（key 带 UUID），可以放心让浏览器缓存一天
                .setCachePeriod(86400);
    }
}
