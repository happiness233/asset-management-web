package com.asset.module.session.controller;

import com.asset.common.api.R;
import com.asset.module.session.service.AdminSessionService;
import com.asset.security.AdminPermission;
import com.asset.security.AuthContext;
import com.asset.security.AuthCookie;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 后台「在线会话」：查看、踢掉某一个、退出其他设备、主动登出。 */
@Tag(name = "后台-管理员会话", description = "服务端会话台账与单会话吊销")
@RestController
@RequestMapping("/api/admin/sessions")
public class AdminSessionController {

    private final AdminSessionService service;

    public AdminSessionController(AdminSessionService service) {
        this.service = service;
    }

    @Operation(summary = "在线会话列表", description = "SYSTEM 看全平台，其他管理员只看自己；含当前会话标记与失效标记")
    @GetMapping
    @RequirePermission(value = AdminPermission.ADMIN, action = "查看在线会话", write = false)
    public R<List<Map<String, Object>>> list(HttpServletRequest request) {
        return R.ok(service.list(AuthContext.get(), tokenOf(request)));
    }

    @Operation(summary = "吊销指定会话", description = "只让这一个 token 失效，其他设备不受影响")
    @PostMapping("/{id}/revoke")
    @RequirePermission(value = AdminPermission.ADMIN, action = "吊销管理员会话")
    public R<Void> revoke(@PathVariable Long id) {
        service.revoke(id, AuthContext.get());
        return R.ok();
    }

    @Operation(summary = "退出其他设备")
    @PostMapping("/revoke-others")
    @RequirePermission(value = AdminPermission.ADMIN, action = "退出其他设备")
    public R<Integer> revokeOthers(HttpServletRequest request) {
        return R.ok(service.revokeOthers(AuthContext.get(), tokenOf(request)));
    }

    @Operation(summary = "主动登出当前会话")
    @PostMapping("/logout")
    // 只读账号也必须能正常退出；登出只销毁自己的会话，不属于"写业务数据"。
    // 这里不挂 @RequirePermission：/system、运营、只读账号都可能有不同的权限点，
    // 但 `/api/admin/**` 已按 ADMIN 角色鉴权，再要求 ADMIN 治理权限会误伤只读演示账号。
    public R<Void> logout(HttpServletRequest request) {
        service.logout(tokenOf(request));
        return R.ok();
    }

    private String tokenOf(HttpServletRequest request) {
        // 优先 httpOnly Cookie（浏览器自动携带），回退 Authorization Header（E2E 脚本）
        String fromCookie = AuthCookie.read(request);
        if (fromCookie != null) return fromCookie;
        String header = request.getHeader("Authorization");
        if (header == null) return null;
        String prefix = "Bearer ";
        return header.startsWith(prefix) ? header.substring(prefix.length()).trim() : header.trim();
    }
}
