package com.asset.module.invite.controller;

import com.asset.common.api.R;
import com.asset.module.invite.dto.InviteDtos;
import com.asset.module.invite.service.InviteCodeService;
import com.asset.security.AdminPermission;
import com.asset.security.AuthContext;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 邀请码管理（企业注册准入凭证）。
 *
 * <p>权限点为 {@code INVITE}；删除额外要求系统管理员 / 超管，在服务层校验
 * （界面隐藏不算，接口必须自己拦）。
 */
@Tag(name = "后台-邀请码管理", description = "生成、作废、删除、查询企业注册邀请码")
@RestController
@RequestMapping("/api/admin/invite-codes")
public class AdminInviteCodeController {

    private final InviteCodeService service;

    public AdminInviteCodeController(InviteCodeService service) {
        this.service = service;
    }

    @Operation(summary = "邀请码列表", description = "status 支持 UNUSED/USED/VOID/EXPIRED，后两者为推导值")
    @GetMapping
    @RequirePermission(value = AdminPermission.INVITE, action = "查看邀请码", write = false)
    public R<List<InviteDtos.InviteCodeVO>> list(@RequestParam(required = false) String status,
                                                 @RequestParam(required = false) String keyword) {
        return R.ok(service.list(status, keyword));
    }

    @Operation(summary = "批量生成邀请码", description = "返回新生成的码；单次上限 50")
    @PostMapping("/generate")
    @RequirePermission(value = AdminPermission.INVITE, action = "生成邀请码")
    public R<List<InviteDtos.InviteCodeVO>> generate(@Valid @RequestBody InviteDtos.GenerateRequest request) {
        return R.ok(service.generate(AuthContext.require(), request));
    }

    @Operation(summary = "作废邀请码", description = "仅未使用可作废，原因必填；已使用的记录保留")
    @PostMapping("/{id}/void")
    @RequirePermission(value = AdminPermission.INVITE, action = "作废邀请码")
    public R<Void> voidCode(@PathVariable Long id, @Valid @RequestBody InviteDtos.VoidRequest request) {
        service.voidCode(AuthContext.require(), id, request.reason());
        return R.ok();
    }

    @Operation(summary = "删除邀请码（逻辑删除）", description = "仅系统管理员 / 超管；已使用的码不可删")
    @DeleteMapping("/{id}")
    @RequirePermission(value = AdminPermission.INVITE, action = "删除邀请码")
    public R<Void> delete(@PathVariable Long id) {
        service.delete(AuthContext.require(), id);
        return R.ok();
    }
}
