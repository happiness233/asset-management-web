package com.asset.module.system.controller;

import com.asset.common.api.R;
import com.asset.module.system.service.ApprovalService;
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
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 敏感操作双人复核。
 *
 * <p>权限统一走「系统管理（ADMIN）」：能发起/复核的都是管理员治理链条上的人，
 * 与「账号治理（USER/ENTERPRISE）」分开——前者管管理员，后者管业务用户。
 */
@Tag(name = "后台-敏感操作复核", description = "发起 / 批准 / 驳回 / 撤回")
@RestController
@RequestMapping("/api/admin/approvals")
public class AdminApprovalController {

    private final ApprovalService service;

    public AdminApprovalController(ApprovalService service) {
        this.service = service;
    }

    @Operation(summary = "复核单列表")
    @GetMapping
    @RequirePermission(value = AdminPermission.ADMIN, action = "查看复核单", write = false)
    public R<List<Map<String, Object>>> list() {
        return R.ok(service.list());
    }

    @Operation(summary = "待处理数量", description = "顶栏/侧栏角标用，不返回明细")
    @GetMapping("/pending-count")
    @RequirePermission(value = AdminPermission.ADMIN, action = "查看待复核数量", write = false)
    public R<Map<String, Object>> pendingCount() {
        return R.ok(Map.of("count", service.pendingCount()));
    }

    @Operation(summary = "发起复核", description = "策略未开启双人复核时直接 400；需动态口令")
    @PostMapping
    @RequirePermission(value = AdminPermission.ADMIN, action = "发起敏感操作复核")
    public R<Map<String, Object>> create(@RequestBody CreateRequest request) {
        return R.ok(service.create(request.action(), request.targetId(), request.targetName(),
                request.summary(), request.payload(), request.mfaCode(), AuthContext.get()));
    }

    @Operation(summary = "批准 / 驳回", description = "批准即执行；不能复核自己发起的单")
    @PostMapping("/{id}/review")
    @RequirePermission(value = AdminPermission.ADMIN, action = "复核敏感操作")
    public R<Map<String, Object>> review(@PathVariable Long id, @RequestBody ReviewRequest request) {
        return R.ok(service.review(id, Boolean.TRUE.equals(request.approve()), request.remark(),
                AuthContext.get()));
    }

    @Operation(summary = "撤回", description = "只能撤回自己发起且仍待处理的单")
    @PostMapping("/{id}/cancel")
    @RequirePermission(value = AdminPermission.ADMIN, action = "撤回敏感操作复核")
    public R<Void> cancel(@PathVariable Long id) {
        service.cancel(id, AuthContext.get());
        return R.ok();
    }

    public record CreateRequest(String action, Long targetId, String targetName, String summary,
                                Map<String, Object> payload, String mfaCode) {
    }

    public record ReviewRequest(Boolean approve, String remark) {
    }
}
