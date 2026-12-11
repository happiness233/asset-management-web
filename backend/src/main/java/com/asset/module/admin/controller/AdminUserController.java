package com.asset.module.admin.controller;

import com.asset.common.api.R;
import com.asset.module.admin.dto.AccountActionRequest;
import com.asset.module.admin.dto.AdminUserVO;
import com.asset.module.admin.service.AdminUserService;
import com.asset.security.AdminPermission;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 账号治理（后台）：用户管理 + 企业管理。
 *
 * <p>两个页面共用这一套接口——字段与动作本来就是同一批，只在 {@code type} 与筛选口径上不同。
 * 权限用「USER 或 ENTERPRISE 任一」：只开通企业管理的运营也该能封企业账号。
 *
 * <p>管理员账号不在范围内（由 {@code /api/admin/accounts} 治理），服务层会拒绝。
 */
@Tag(name = "后台-账号治理", description = "用户 / 企业账号的列表、详情、封禁、注销复核、删除与站内信")
@RestController
@RequestMapping("/api/admin/users")
public class AdminUserController {

    private final AdminUserService service;

    public AdminUserController(AdminUserService service) {
        this.service = service;
    }

    @Operation(summary = "账号列表", description = "type=PERSONAL 用户管理 / ENTERPRISE 企业管理；默认不列已注销")
    @GetMapping
    @RequirePermission(value = AdminPermission.USER, anyOf = {AdminPermission.ENTERPRISE},
            action = "查看账号列表", write = false)
    public R<List<AdminUserVO>> list(@RequestParam(required = false) String type,
                                     @RequestParam(required = false) String keyword,
                                     @RequestParam(required = false) String status,
                                     @RequestParam(required = false) String verifyStatus,
                                     @RequestParam(defaultValue = "false") boolean cancelPending,
                                     @RequestParam(defaultValue = "false") boolean unbanPending) {
        return R.ok(service.list(type, keyword, status, verifyStatus, cancelPending, unbanPending));
    }

    @Operation(summary = "账号详情", description = "账号 + 意向 + 发布 + 收藏 + 浏览记录 + 最近登录")
    @GetMapping("/{id}")
    @RequirePermission(value = AdminPermission.USER, anyOf = {AdminPermission.ENTERPRISE},
            action = "查看账号详情", write = false)
    public R<Map<String, Object>> detail(@PathVariable Long id) {
        return R.ok(service.detail(id));
    }

    @Operation(summary = "封禁账号", description = "原因必填；默认连带下架其在售资产")
    @PostMapping("/{id}/ban")
    @RequirePermission(value = AdminPermission.USER, anyOf = {AdminPermission.ENTERPRISE}, action = "封禁账号")
    public R<Map<String, Object>> ban(@PathVariable Long id, @RequestBody AccountActionRequest req) {
        int offlineCount = service.ban(id, req.reason(), req.offlineAssetsOrDefault());
        return R.ok(Map.of("offlineCount", offlineCount));
    }

    @Operation(summary = "解封账号")
    @PostMapping("/{id}/unban")
    @RequirePermission(value = AdminPermission.USER, anyOf = {AdminPermission.ENTERPRISE}, action = "解封账号")
    public R<Void> unban(@PathVariable Long id) {
        service.unban(id);
        return R.ok();
    }

    @Operation(summary = "申请解封（运营发起，超管复核）")
    @PostMapping("/{id}/unban-request")
    @RequirePermission(value = AdminPermission.USER, anyOf = {AdminPermission.ENTERPRISE}, action = "申请解封")
    public R<Void> requestUnban(@PathVariable Long id, @RequestBody AccountActionRequest req) {
        service.requestUnban(id, req.reason());
        return R.ok();
    }

    @Operation(summary = "复核解封申请")
    @PostMapping("/{id}/unban-review")
    @RequirePermission(value = AdminPermission.USER, anyOf = {AdminPermission.ENTERPRISE}, action = "复核解封申请")
    public R<Void> reviewUnban(@PathVariable Long id, @RequestBody AccountActionRequest req) {
        service.reviewUnban(id, Boolean.TRUE.equals(req.approved()), req.remark());
        return R.ok();
    }

    @Operation(summary = "复核注销申请", description = "通过即逻辑删除并连带下架资产；驳回必填原因")
    @PostMapping("/{id}/cancel-review")
    @RequirePermission(value = AdminPermission.USER, anyOf = {AdminPermission.ENTERPRISE}, action = "处理注销申请")
    public R<Map<String, Object>> reviewCancel(@PathVariable Long id, @RequestBody AccountActionRequest req) {
        int offlineCount = service.reviewCancel(id, Boolean.TRUE.equals(req.approved()),
                req.remark(), req.offlineAssetsOrDefault());
        return R.ok(Map.of("offlineCount", offlineCount));
    }

    @Operation(summary = "删除账号", description = "逻辑删除，可在「已注销」筛选中恢复")
    @DeleteMapping("/{id}")
    @RequirePermission(value = AdminPermission.USER, anyOf = {AdminPermission.ENTERPRISE}, action = "删除账号")
    public R<Map<String, Object>> delete(@PathVariable Long id,
                                         @RequestParam(required = false) String reason,
                                         @RequestParam(defaultValue = "true") boolean offlineAssets) {
        int offlineCount = service.delete(id, reason, offlineAssets);
        return R.ok(Map.of("offlineCount", offlineCount));
    }

    @Operation(summary = "恢复账号")
    @PostMapping("/{id}/restore")
    @RequirePermission(value = AdminPermission.USER, anyOf = {AdminPermission.ENTERPRISE}, action = "恢复账号")
    public R<Void> restore(@PathVariable Long id) {
        service.restore(id);
        return R.ok();
    }

    @Operation(summary = "发站内信", description = "对象型操作，一次一个账号")
    @PostMapping("/{id}/messages")
    @RequirePermission(value = AdminPermission.USER, anyOf = {AdminPermission.ENTERPRISE}, action = "发送站内信")
    public R<Void> sendMessage(@PathVariable Long id, @RequestBody AccountActionRequest req) {
        service.sendMessage(id, req.title(), req.content(), req.type());
        return R.ok();
    }
}
