package com.asset.module.feature.controller;

import com.asset.common.api.R;
import com.asset.module.feature.dto.FeatureDtos;
import com.asset.module.feature.service.FeatureSwitchService;
import com.asset.security.AdminPermission;
import com.asset.security.AuthContext;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 后台：功能开关管理。
 *
 * <p>权限用新增的 {@code FEATURE} 模块：SYSTEM 天然拥有，也可以单独授予某个 SUPER/ADMIN。
 * **没有新增/删除接口**——功能清单是代码里登记的常量，能加的只有状态。
 */
@Tag(name = "后台-功能开关", description = "迭代期间从后台停用/只读某个功能")
@RestController
@RequestMapping("/api/admin/features")
public class AdminFeatureController {

    private final FeatureSwitchService service;

    public AdminFeatureController(FeatureSwitchService service) {
        this.service = service;
    }

    @Operation(summary = "功能开关列表", description = "含自身状态与叠加父级后的生效状态")
    @GetMapping
    @RequirePermission(value = AdminPermission.FEATURE, action = "查看功能开关", write = false)
    public R<List<FeatureDtos.FeatureVO>> list() {
        return R.ok(service.adminList());
    }

    /**
     * 后台按钮锁定用：只要登录就能读，**不需要 FEATURE 权限**。
     *
     * <p>运营管理员的默认权限里没有 FEATURE，但他们的页面要能显示
     * 「标记成交维护中」「批量操作已停用」。所以单独开这条窄接口：
     * 只返回后台/共用范围内不可用的功能，不含清单与内部说明。
     */
    @Operation(summary = "后台不可用功能", description = "已登录管理员可读；用于锁定按钮并显示原因")
    @GetMapping("/effective")
    public R<List<FeatureDtos.PortalFeatureVO>> effective() {
        return R.ok(service.adminEffectiveList());
    }

    @Operation(summary = "调整功能状态", description = "state=ON|READONLY|OFF；停用与只读必须填原因")
    @PutMapping("/{code}")
    @RequirePermission(value = AdminPermission.FEATURE, action = "调整功能开关")
    public R<Void> update(@PathVariable String code,
                          @RequestBody FeatureDtos.UpdateRequest request) {
        service.update(code, request, AuthContext.get());
        return R.ok();
    }
}
