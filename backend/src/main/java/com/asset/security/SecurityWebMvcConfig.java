package com.asset.security;

import com.asset.module.admin.service.DeniedAuditLogger;
import com.asset.module.feature.security.FeatureSwitchInterceptor;
import com.asset.module.feature.security.MaintenanceInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 注册服务端拦截器。
 *
 * <p>只挂在后台接口（/api/admin/**）上：前台用户接口有自己的实名 / 归属校验，
 * 混在一起会让错误提示变得含糊。
 *
 * <p>顺序：权限在前、功能开关在后。
 * 没权限的人先拿到 403（不该从"维护中"反推出系统里有这个功能），
 * 有权限的人再判断功能是否停用，提示才是"该功能升级维护中"。
 * 功能开关拦截器覆盖 /api/**，前台与后台都要拦——前端隐藏只是体验。
 */
@Configuration
public class SecurityWebMvcConfig implements WebMvcConfigurer {

    private final FeatureSwitchInterceptor featureSwitchInterceptor;
    private final MaintenanceInterceptor maintenanceInterceptor;
    private final DeniedAuditLogger deniedAudit;

    public SecurityWebMvcConfig(FeatureSwitchInterceptor featureSwitchInterceptor,
                                MaintenanceInterceptor maintenanceInterceptor,
                                DeniedAuditLogger deniedAudit) {
        this.featureSwitchInterceptor = featureSwitchInterceptor;
        this.maintenanceInterceptor = maintenanceInterceptor;
        this.deniedAudit = deniedAudit;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new AdminPermissionInterceptor(deniedAudit))
                .addPathPatterns("/api/admin/**")
                .order(0);
        // 顺序：权限 → 维护 → 功能开关。维护中时非 SYSTEM 一律 423，
        // 不必再判功能开关；SYSTEM 穿透后仍受功能开关约束。
        registry.addInterceptor(maintenanceInterceptor)
                .addPathPatterns("/api/**")
                .order(1);
        registry.addInterceptor(featureSwitchInterceptor)
                .addPathPatterns("/api/**")
                .order(2);
    }
}
