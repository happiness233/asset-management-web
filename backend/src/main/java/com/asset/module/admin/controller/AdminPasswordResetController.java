package com.asset.module.admin.controller;

import com.asset.common.api.PageData;
import com.asset.common.api.R;
import com.asset.module.auth.dto.PasswordResetDtos;
import com.asset.module.auth.service.PasswordResetService;
import com.asset.security.AdminPermission;
import com.asset.security.AuthContext;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 后台「密码找回」处理。
 *
 * <p>权限给「用户管理」或「企业管理」其一即可：个人与企业的找回申请是同一张表，
 * 只开通企业管理的运营也该能处理企业的申请，不该被迫再要用户管理。
 */
@Tag(name = "后台-密码找回", description = "核实找回申请，生成一次性重置码")
@RestController
@RequestMapping("/api/admin/password-resets")
public class AdminPasswordResetController {

    private final PasswordResetService service;

    public AdminPasswordResetController(PasswordResetService service) {
        this.service = service;
    }

    @Operation(summary = "找回申请列表",
            description = "默认只看待核实；短信自助记录（来源 SMS）状态多为已完成，需显式筛选状态/来源")
    @GetMapping
    @RequirePermission(value = AdminPermission.USER,
            anyOf = AdminPermission.ENTERPRISE, action = "查看密码找回申请", write = false)
    public R<PageData<PasswordResetDtos.AdminRowVO>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        return R.ok(service.adminList(status, keyword, source, page, size));
    }

    @Operation(summary = "核实通过并生成重置码",
            description = "返回的 6 位码只出现这一次，需电话/当面告知本人；10 分钟有效")
    @PostMapping("/{id}/approve")
    @RequirePermission(value = AdminPermission.USER,
            anyOf = AdminPermission.ENTERPRISE, action = "核实密码找回申请")
    public R<PasswordResetDtos.ApproveResult> approve(@PathVariable Long id) {
        return R.ok(service.approve(id, AuthContext.get()));
    }

    @Operation(summary = "驳回申请", description = "必须填原因，用户会在查询页看到")
    @PostMapping("/{id}/reject")
    @RequirePermission(value = AdminPermission.USER,
            anyOf = AdminPermission.ENTERPRISE, action = "驳回密码找回申请")
    public R<Void> reject(@PathVariable Long id, @RequestBody PasswordResetDtos.RejectRequest req) {
        service.reject(id, req == null ? null : req.remark(), AuthContext.get());
        return R.ok();
    }
}
