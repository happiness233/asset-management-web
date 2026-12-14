package com.asset.module.feature.controller;

import com.asset.common.api.R;
import com.asset.module.feature.dto.FeatureDtos;
import com.asset.module.feature.service.FeatureSwitchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 前台：当前哪些功能不可用（匿名可读）。
 *
 * <p>只返回**非启用**的前台功能，且只有「状态 / 原因 / 预计恢复」——
 * 功能清单与内部说明不外泄。前端用它隐藏入口、渲染维护页；
 * 真正的拦截在 {@code FeatureSwitchInterceptor}，这里只是体验层。
 */
@Tag(name = "前台-功能状态", description = "停用/只读的功能列表，用于隐藏入口与维护页")
@RestController
@RequestMapping("/api/portal")
public class PortalFeatureController {

    private final FeatureSwitchService service;

    public PortalFeatureController(FeatureSwitchService service) {
        this.service = service;
    }

    @Operation(summary = "不可用的前台功能")
    @GetMapping("/features")
    public R<List<FeatureDtos.PortalFeatureVO>> list() {
        return R.ok(service.portalList());
    }

    /**
     * 站点维护态（匿名可读）：前端启动时先问这一句，维护中就直接进全屏维护页。
     *
     * <p>只下发"是否在维护 + 原因 + 预计恢复"，不下发任何内部清单。
     * 真正的拦截在服务端的 MaintenanceInterceptor——这里只是体验层。
     */
    @Operation(summary = "站点维护状态")
    @GetMapping("/maintenance")
    public R<FeatureDtos.PortalFeatureVO> maintenance() {
        var row = service.maintenanceRow();
        String reason = row == null ? null : row.getReason();
        java.time.LocalDate eta = row == null ? null : row.getEta();
        return R.ok(new FeatureDtos.PortalFeatureVO(
                "SITE_MAINTENANCE",
                service.inMaintenance() ? "ON" : "OFF",
                reason, eta));
    }
}
