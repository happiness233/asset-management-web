package com.asset.module.auth.controller;

import com.asset.common.api.R;
import com.asset.module.auth.dto.PasswordResetDtos;
import com.asset.module.auth.service.PasswordResetService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 前台「忘记密码」（匿名）。
 *
 * <p>三步：提交申请 → 查进度 → 凭重置码设新密码。
 * 另有**手机验证码自助重置**（个人账号）：发码 → 验码换票 → 凭票改密；
 * 企业账号只走人工，短信通道未接入时自助入口对用户锁定。
 * 放在 `/api/auth/**` 下并加入匿名白名单与频控：找回密码的人本来就登录不了。
 *
 * <p>**申请接口不透露账号是否存在**：信息匹配与否返回同一形状，
 * 具体状态只在"编号 + 手机后四位"都正确时才能查到。
 */
@Tag(name = "前台-忘记密码", description = "人工核实 + 一次性重置码")
@RestController
@RequestMapping("/api/auth/password-reset")
public class PortalPasswordResetController {

    private final PasswordResetService service;

    public PortalPasswordResetController(PasswordResetService service) {
        this.service = service;
    }

    @Operation(summary = "提交找回申请", description = "账号 + 注册手机号 + 证件后四位；信息不匹配也返回成功形状")
    @PostMapping("/request")
    public R<PasswordResetDtos.ApplyResult> request(@RequestBody PasswordResetDtos.ApplyRequest req,
                                                    HttpServletRequest http) {
        return R.ok(service.apply(req, clientIp(http)));
    }

    @Operation(summary = "查询进度", description = "需申请编号 + 手机号后四位")
    @GetMapping("/status")
    public R<PasswordResetDtos.StatusVO> status(@RequestParam String requestNo,
                                                @RequestParam String phoneTail) {
        return R.ok(service.status(requestNo, phoneTail));
    }

    @Operation(summary = "用重置码设置新密码", description = "重置码 10 分钟有效，错误 5 次作废")
    @PostMapping("/confirm")
    public R<Void> confirm(@RequestBody PasswordResetDtos.ConfirmRequest req,
                           HttpServletRequest http) {
        service.confirm(req, clientIp(http));
        return R.ok();
    }

    // ---------------- 手机验证码自助重置（个人账号；通道未接入时锁定） ----------------

    @Operation(summary = "发送重置验证码",
            description = "按注册手机号发码；号码未注册也返回同一形状（防探测），企业账号请走人工")
    @PostMapping("/sms/send")
    public R<PasswordResetDtos.SmsSendResult> sendSms(
            @RequestBody PasswordResetDtos.SmsSendRequest req, HttpServletRequest http) {
        return R.ok(service.sendSms(req == null ? null : req.phone(), clientIp(http)));
    }

    @Operation(summary = "校验验证码换票据", description = "返回一次性票据，10 分钟内凭它设置新密码")
    @PostMapping("/sms/verify")
    public R<PasswordResetDtos.SmsTicketVO> verifySms(
            @RequestBody PasswordResetDtos.SmsVerifyRequest req, HttpServletRequest http) {
        return R.ok(service.verifySms(req == null ? null : req.phone(),
                req == null ? null : req.code(), clientIp(http)));
    }

    @Operation(summary = "凭票据设置新密码", description = "票据一次性；成功后所有会话强制下线")
    @PostMapping("/sms/confirm")
    public R<Void> confirmSms(@RequestBody PasswordResetDtos.SmsConfirmRequest req,
                              HttpServletRequest http) {
        service.confirmSms(req, clientIp(http));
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
