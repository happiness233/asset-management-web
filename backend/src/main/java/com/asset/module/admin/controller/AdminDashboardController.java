package com.asset.module.admin.controller;

import com.asset.common.api.R;
import com.asset.module.admin.service.DashboardService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 后台工作台。
 *
 * <p>不加 {@code @RequirePermission}：工作台是登录后的第一屏，只做只读聚合，
 * 任何管理员都该看到自己负责范围的进度；敏感数据（手机号、身份证号）不在这里出现。
 */
@Tag(name = "后台-工作台", description = "资产、线索、账号治理的只读统计")
@RestController
@RequestMapping("/api/admin")
public class AdminDashboardController {

    private final DashboardService dashboardService;

    public AdminDashboardController(DashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    @Operation(summary = "工作台统计", description = "口径与各列表页一致；线索排除已删除，法拍报名单独统计")
    @GetMapping("/dashboard")
    public R<Map<String, Object>> dashboard() {
        return R.ok(dashboardService.overview());
    }
}
