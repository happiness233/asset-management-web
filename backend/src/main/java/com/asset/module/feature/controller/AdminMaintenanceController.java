package com.asset.module.feature.controller;

import com.asset.common.api.R;
import com.asset.module.feature.dto.FeatureDtos;
import com.asset.module.feature.service.MaintenanceService;
import com.asset.security.AdminPermission;
import com.asset.security.AuthContext;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 后台：站点维护设置（独立于功能开关）。
 *
 * <p>用 FEATURE 权限管理，但措辞是"开启/关闭维护"，不走功能开关的 ON/OFF 三态语义。
 */
@Tag(name = "后台-站点维护", description = "全站维护模式的开启/关闭与原因")
@RestController
@RequestMapping("/api/admin/maintenance")
public class AdminMaintenanceController {

    private final MaintenanceService service;

    public AdminMaintenanceController(MaintenanceService service) {
        this.service = service;
    }

    @Operation(summary = "查看站点维护状态")
    @GetMapping
    @RequirePermission(value = AdminPermission.FEATURE, action = "查看站点维护", write = false)
    public R<FeatureDtos.MaintenanceVO> get() {
        return R.ok(service.state());
    }

    @Operation(summary = "设置站点维护", description = "enabled=true 开启维护，必须填原因")
    @PutMapping
    @RequirePermission(value = AdminPermission.FEATURE, action = "设置站点维护")
    public R<Void> update(@RequestBody FeatureDtos.MaintenanceUpdateRequest request) {
        service.update(request, AuthContext.get());
        return R.ok();
    }

    /** 设置维护时段：到点自动开/关维护，人工开关会清空时段 */
    @Operation(summary = "设置维护时段", description = "windowStart/windowEnd 到点自动开关；传空清空时段")
    @PutMapping("/window")
    @RequirePermission(value = AdminPermission.FEATURE, action = "设置维护时段")
    public R<Void> updateWindow(@RequestBody FeatureDtos.MaintenanceUpdateRequest request) {
        service.updateWindow(request.windowStart(), request.windowEnd(),
                request.reason(), AuthContext.get());
        return R.ok();
    }
}
