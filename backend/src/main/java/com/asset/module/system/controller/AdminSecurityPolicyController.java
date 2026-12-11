package com.asset.module.system.controller;

import com.asset.common.api.R;
import com.asset.module.system.service.SecurityPolicyService;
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

import java.util.Map;

/**
 * 安全策略（系统管理 → 安全策略）。
 *
 * <p>读：后台任何有「系统管理」权限的账号都要能读到（页面初始化、密码校验提示都要用）；
 * 写：**只有系统管理员**——这条策略决定登录锁定、密码强度、MFA 与双人复核是否开启，
 * 让运营管理员能改等于给业务方一把关掉审计的钥匙。
 */
@Tag(name = "后台-安全策略", description = "空闲超时 / 失败锁定 / 密码强度 / MFA / 双人复核")
@RestController
@RequestMapping("/api/admin/security-policy")
public class AdminSecurityPolicyController {

    private final SecurityPolicyService service;

    public AdminSecurityPolicyController(SecurityPolicyService service) {
        this.service = service;
    }

    @Operation(summary = "读取安全策略")
    @GetMapping
    @RequirePermission(value = AdminPermission.ADMIN, action = "查看安全策略", write = false)
    public R<Map<String, Object>> get() {
        return R.ok(service.current());
    }

    @Operation(summary = "修改安全策略", description = "仅系统管理员；只传要改的项，越界值直接 400")
    @PutMapping
    @RequirePermission(value = AdminPermission.ADMIN, action = "修改安全策略")
    public R<Map<String, Object>> update(@RequestBody Map<String, Object> patch) {
        return R.ok(service.update(patch, AuthContext.get()));
    }
}
