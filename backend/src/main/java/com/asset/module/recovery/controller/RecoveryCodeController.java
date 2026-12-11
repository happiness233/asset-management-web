package com.asset.module.recovery.controller;

import com.asset.common.api.R;
import com.asset.module.recovery.dto.RecoveryRequest;
import com.asset.module.recovery.service.RecoveryCodeService;
import com.asset.security.AdminPermission;
import com.asset.security.AuthContext;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 离线应急恢复码：生成（SYSTEM）与匿名双人恢复。 */
@Tag(name = "应急恢复", description = "SYSTEM 被锁死时的离线双人恢复通道")
@RestController
public class RecoveryCodeController {

    private final RecoveryCodeService service;

    public RecoveryCodeController(RecoveryCodeService service) {
        this.service = service;
    }

    @Operation(summary = "生成一次性恢复码", description = "仅 SYSTEM；明文只返回一次，生成即作废旧码，7 天有效")
    @PostMapping("/api/admin/recovery-codes")
    @RequirePermission(value = AdminPermission.ADMIN, action = "生成离线恢复码")
    public R<Map<String, Object>> generate() {
        return R.ok(service.generate(AuthContext.get()));
    }

    @Operation(summary = "应急恢复系统管理员",
            description = "匿名；需恢复码 + 另一名启用中 SUPER 的账号密码；成功后旧会话全部失效")
    @PostMapping("/api/auth/recover-system")
    public R<Void> recover(@RequestBody RecoveryRequest request, HttpServletRequest http) {
        service.recover(request, clientIp(http), http.getHeader("User-Agent"));
        return R.ok();
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
