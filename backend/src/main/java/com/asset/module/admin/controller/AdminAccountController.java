package com.asset.module.admin.controller;

import com.asset.common.api.R;
import com.asset.module.admin.dto.AdminAccountVO;
import com.asset.module.admin.dto.AdminCreateRequest;
import com.asset.module.admin.dto.AdminUpdateRequest;
import com.asset.module.admin.dto.ResetPasswordRequest;
import com.asset.module.admin.service.AdminAccountService;
import com.asset.security.AdminPermission;
import com.asset.security.AuthContext;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 管理员账号治理接口（后台「系统管理 → 管理员」）。
 *
 * <p>权限：{@link AdminPermission#ADMIN}（账号治理模块）。该权限默认只授予
 * SYSTEM 与 SUPER；运营管理员即使被临时授权了其它全部模块，也拿不到这个权限。
 *
 * <p>所有层级判断都在 {@code AdminAccountService} 里按 {@code AuthContext} 的身份做，
 * 请求体里的 {@code adminRole} 只表示「想创建/改成哪一级」，不表示「我有权这么做」。
 */
@Tag(name = "后台-管理员账号", description = "管理员列表、新增、修改、停用、重置密码、删除")
@RestController
@RequestMapping("/api/admin/accounts")
public class AdminAccountController {

    private final AdminAccountService service;

    public AdminAccountController(AdminAccountService service) {
        this.service = service;
    }

    @Operation(summary = "管理员列表")
    @GetMapping
    @RequirePermission(value = AdminPermission.ADMIN, action = "查看管理员列表", write = false)
    public R<List<AdminAccountVO>> list() {
        return R.ok(service.list());
    }

    @Operation(summary = "新增管理员", description = "SYSTEM 可创建 SUPER/ADMIN；SUPER 只能创建 ADMIN")
    @PostMapping
    @RequirePermission(value = AdminPermission.ADMIN, action = "新增管理员")
    public R<Long> create(@Valid @RequestBody AdminCreateRequest request) {
        return R.ok(service.create(request));
    }

    @Operation(summary = "修改管理员", description = "显示名、手机号、层级、模块权限、数据范围（部分更新）")
    @PutMapping("/{id}")
    @RequirePermission(value = AdminPermission.ADMIN, action = "修改管理员")
    public R<Void> update(@PathVariable Long id, @RequestBody AdminUpdateRequest request) {
        service.update(id, request);
        return R.ok();
    }

    @Operation(summary = "停用 / 启用管理员")
    @PatchMapping("/{id}/status")
    @RequirePermission(value = AdminPermission.ADMIN, action = "停用或启用管理员")
    public R<Void> toggle(@PathVariable Long id, @RequestBody ToggleRequest request) {
        service.toggle(id, Boolean.TRUE.equals(request.enabled()));
        return R.ok();
    }

    @Operation(summary = "超级管理员强制停用额度",
            description = "按操作人 + 自然日统计；limit=-1 表示系统管理员不受限")
    @GetMapping("/force-disable-quota")
    @RequirePermission(value = AdminPermission.ADMIN, action = "查看强制停用额度", write = false)
    public R<Map<String, Object>> forceDisableQuota() {
        return R.ok(service.forceDisableQuota(AuthContext.get()));
    }

    @Operation(summary = "强制停用管理员",
            description = "仅超级管理员；占用当日额度、免复核但必须留审计，额度用完只能走复核")
    @PostMapping("/{id}/force-disable")
    @RequirePermission(value = AdminPermission.ADMIN, action = "强制停用管理员")
    public R<Map<String, Object>> forceDisable(@PathVariable Long id) {
        return R.ok(service.forceDisable(id, AuthContext.get()));
    }

    @Operation(summary = "权限体检", description = "服务端按账号现算：高级管理员不足、到期授权、长期未登录、锁定、孤儿账号")
    @GetMapping("/health")
    @RequirePermission(value = AdminPermission.ADMIN, action = "查看权限体检", write = false)
    public R<List<Map<String, Object>>> health() {
        return R.ok(service.health());
    }

    @Operation(summary = "重置管理员密码")
    @PostMapping("/{id}/reset-password")
    @RequirePermission(value = AdminPermission.ADMIN, action = "重置管理员密码")
    public R<Void> resetPassword(@PathVariable Long id, @Valid @RequestBody ResetPasswordRequest request) {
        service.resetPassword(id, request.password(), request.mfaCode());
        return R.ok();
    }

    @Operation(summary = "删除管理员",
            description = "逻辑删除，历史日志仍保留；策略开启时必须带动态口令（或备用恢复码）")
    @DeleteMapping("/{id}")
    @RequirePermission(value = AdminPermission.ADMIN, action = "删除管理员")
    public R<Void> delete(@PathVariable Long id,
                          @RequestBody(required = false) DeleteRequest request) {
        service.delete(id, request == null ? null : request.mfaCode());
        return R.ok();
    }

    /** 删除管理员请求体（策略关闭时可整个省略） */
    public record DeleteRequest(String mfaCode) {
    }

    /** 启用/停用请求体 */
    public record ToggleRequest(Boolean enabled) {
    }
}
