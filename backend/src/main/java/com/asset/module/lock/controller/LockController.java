package com.asset.module.lock.controller;

import com.asset.common.api.R;
import com.asset.common.exception.BusinessException;
import com.asset.module.lock.service.LockService;
import com.asset.module.portal.entity.Listing;
import com.asset.security.AdminPermission;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 抢先锁定接口（用户端 + 运营释放）。
 *
 * <p>归属只认 token：接口没有 userId 参数，前端少传也不会锁到别人名下。
 */
@Tag(name = "抢先锁定", description = "用户锁定保留期、取消锁定、运营释放、过期清理")
@RestController
@RequestMapping("/api")
public class LockController {

    private final LockService lockService;

    public LockController(LockService lockService) {
        this.lockService = lockService;
    }

    @Operation(summary = "抢先锁定资产", description = "先到先得；一人同时只能锁 1 个；法拍不支持")
    @PostMapping("/portal/listings/{id}/lock")
    public R<Map<String, Object>> lock(@PathVariable Long id, @RequestBody(required = false) Map<String, Object> body) {
        String remark = body == null ? null : (body.get("remark") == null ? null : String.valueOf(body.get("remark")));
        Listing listing = lockService.lock(currentUserId(), id, remark);
        // 只回锁定结果，完整详情由前端重新拉：避免这里再走一遍 AssetVO 的解析
        return R.ok(Map.of(
                "listingId", id,
                "status", listing.getStatus(),
                "lockExpiresAt", listing.getLockExpiresAt() == null ? "" : listing.getLockExpiresAt().toString()));
    }

    @Operation(summary = "取消我的锁定")
    @PostMapping("/portal/listings/{id}/lock/cancel")
    public R<Void> cancel(@PathVariable Long id) {
        lockService.cancel(currentUserId(), id);
        return R.ok();
    }

    @Operation(summary = "清理我自己的过期锁定", description = "进入应用/打开详情时调用，幂等")
    @PostMapping("/portal/my/locks/expire")
    public R<Map<String, Object>> expireMine() {
        return R.ok(Map.of("count", lockService.expireMine(currentUserId())));
    }

    @Operation(summary = "运营释放锁定", description = "资产重新开放；可选原因会写进站内信与操作日志")
    @PostMapping("/admin/listings/{id}/release-lock")
    @RequirePermission(value = AdminPermission.ASSET, action = "释放资产锁定")
    public R<Void> release(@PathVariable Long id, @RequestBody(required = false) Map<String, Object> body) {
        String reason = body == null ? null : (body.get("reason") == null ? null : String.valueOf(body.get("reason")));
        lockService.releaseByAdmin(AuthContext.require(), id, reason);
        return R.ok();
    }

    @Operation(summary = "清理全部过期锁定", description = "后台资产列表加载时顺带调用；返回本次释放条数")
    @PostMapping("/admin/listings/expire-locks")
    @RequirePermission(value = AdminPermission.ASSET, action = "清理过期锁定", write = false)
    public R<Map<String, Object>> expireAll() {
        return R.ok(Map.of("count", lockService.expireAll()));
    }

    private Long currentUserId() {
        AdminPrincipal principal = AuthContext.get();
        if (principal == null || principal.accountId() == null) {
            throw BusinessException.unauthorized("请先登录");
        }
        return principal.accountId();
    }
}
