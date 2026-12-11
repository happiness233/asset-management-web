package com.asset.module.auth.controller;

import com.asset.common.api.R;
import com.asset.module.auth.service.MfaService;
import com.asset.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 管理员动态口令（TOTP）：只作用于**当前登录账号自己**。
 *
 * <p>刻意不提供"管理员给他人重置动态口令"的接口：那等于给绕过二次验证开了后门
 * （先把别人的口令重置成自己知道的密钥，再用它通过敏感操作校验）。
 * 账号丢失手机只能走线下流程，由系统管理员清 `mfa_secret` 并留审计。
 */
@Tag(name = "后台-我的动态口令", description = "TOTP 绑定 / 解绑 / 状态")
@RestController
@RequestMapping("/api/admin/me/mfa")
public class AdminMfaController {

    private final MfaService service;

    public AdminMfaController(MfaService service) {
        this.service = service;
    }

    @Operation(summary = "动态口令状态")
    @GetMapping
    public R<Map<String, Object>> status() {
        return R.ok(service.status(AuthContext.get()));
    }

    @Operation(summary = "生成密钥", description = "返回 otpauth URI 与明文密钥；此时尚未绑定，需再提交一次验证码")
    @PostMapping("/secret")
    public R<Map<String, Object>> start() {
        return R.ok(service.startBind(AuthContext.get()));
    }

    @Operation(summary = "绑定动态口令",
            description = "绑定成功后**同时签发一批一次性恢复码**（明文只返回这一次）")
    @PostMapping("/bind")
    public R<Map<String, Object>> bind(@RequestBody CodeRequest request) {
        java.util.List<String> codes = service.bind(AuthContext.get(), request.code());
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("recoveryCodes", codes);
        return R.ok(data);
    }

    @Operation(summary = "剩余恢复码数量")
    @GetMapping("/recovery")
    public R<Map<String, Object>> recoveryStatus() {
        Map<String, Object> status = service.status(AuthContext.get());
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("remaining", status.get("recoveryRemaining"));
        data.put("format", status.get("recoveryFormat"));
        return R.ok(data);
    }

    @Operation(summary = "重新生成恢复码",
            description = "需要当前 6 位口令（或一个未使用的恢复码）证明设备仍在手上；旧码立即作废")
    @PostMapping("/recovery")
    public R<Map<String, Object>> regenerateRecovery(@RequestBody CodeRequest request) {
        java.util.List<String> codes = service.regenerateRecovery(AuthContext.get(), request.code());
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("recoveryCodes", codes);
        return R.ok(data);
    }

    @Operation(summary = "信任设备列表", description = "当前账号仍然有效的免二次验证设备")
    @GetMapping("/devices")
    public R<java.util.List<java.util.Map<String, Object>>> devices() {
        return R.ok(service.trustedDeviceList(AuthContext.get()));
    }

    @Operation(summary = "信任当前设备",
            description = "需先输一次口令证明手机在手上；返回的令牌只在这一次下发，前端存本地")
    @PostMapping("/devices")
    public R<java.util.Map<String, Object>> trustDevice(@RequestBody TrustRequest request) {
        return R.ok(service.trustCurrentDevice(AuthContext.get(), request.code(), request.days(), request.label()));
    }

    @Operation(summary = "撤销一台信任设备")
    @DeleteMapping("/devices/{id}")
    public R<Void> revokeDevice(@org.springframework.web.bind.annotation.PathVariable Long id) {
        service.revokeTrustedDevice(AuthContext.get(), id);
        return R.ok();
    }

    @Operation(summary = "撤销全部信任设备")
    @DeleteMapping("/devices")
    public R<java.util.Map<String, Object>> revokeAllDevices() {
        int n = service.revokeAllTrustedDevices(AuthContext.get());
        return R.ok(java.util.Map.of("revoked", n));
    }

    @Operation(summary = "解绑动态口令", description = "需再输一次有效口令，证明设备仍在手上")
    @DeleteMapping
    public R<Void> unbind(@RequestBody CodeRequest request) {
        service.unbind(AuthContext.get(), request.code());
        return R.ok();
    }

    public record CodeRequest(String code) {
    }

    /**
     * @param code  当前 6 位口令或恢复码（签发前必须验一次）
     * @param days  信任天数，可选 7 / 14 / 30，不能超过策略上限
     * @param label 设备名（不传则服务端按 UA 猜一个）
     */
    public record TrustRequest(String code, Integer days, String label) {
    }
}
