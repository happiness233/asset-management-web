package com.asset.module.system.controller;

import com.asset.common.api.R;
import com.asset.module.system.entity.AccountCapability;
import com.asset.module.system.service.AccountCapabilityService;
import com.asset.security.AdminPermission;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 账号类型能力标签管理（后台）。
 *
 * <p>用户管理 / 企业管理页的「能力标签」按钮调用这里：列出、新增、改名、调顺序、启停、删除。
 * 只改展示标签，不动权限；写操作会记审计。
 */
@Tag(name = "后台-账号类型能力标签", description = "个人/企业账号展示的能力标签配置")
@RestController
@RequestMapping("/api/admin/account-capabilities")
public class AdminAccountCapabilityController {

    private final AccountCapabilityService service;

    public AdminAccountCapabilityController(AccountCapabilityService service) {
        this.service = service;
    }

    @Operation(summary = "列出全部能力标签（含停用）")
    @GetMapping
    @RequirePermission(value = AdminPermission.ADMIN, action = "查看能力标签", write = false)
    public R<List<AccountCapability>> list() {
        return R.ok(service.listForAdmin());
    }

    @Operation(summary = "新增能力标签")
    @PostMapping
    @RequirePermission(value = AdminPermission.ADMIN, action = "新增能力标签")
    public R<AccountCapability> create(@RequestBody Map<String, Object> body) {
        return R.ok(service.create(
                str(body.get("accountCode")), str(body.get("label")), intOf(body.get("sortNo"))));
    }

    @Operation(summary = "修改能力标签")
    @PutMapping("/{id}")
    @RequirePermission(value = AdminPermission.ADMIN, action = "修改能力标签")
    public R<Void> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        service.update(id, str(body.get("label")), intOf(body.get("sortNo")), intOf(body.get("enabled")));
        return R.ok();
    }

    @Operation(summary = "删除能力标签")
    @DeleteMapping("/{id}")
    @RequirePermission(value = AdminPermission.ADMIN, action = "删除能力标签")
    public R<Void> delete(@PathVariable Long id) {
        service.delete(id);
        return R.ok();
    }

    private static String str(Object v) { return v == null ? null : String.valueOf(v); }
    private static Integer intOf(Object v) {
        if (v == null) return null;
        return v instanceof Number n ? n.intValue() : Integer.valueOf(String.valueOf(v));
    }
}
