package com.asset.module.sms.controller;

import com.asset.common.api.R;
import com.asset.module.sms.dto.SmsDtos;
import com.asset.module.sms.service.SmsCodeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 短信验证码（匿名）。
 *
 * <p>注册、登录前、找回密码的人本来就还没有 token，所以三个接口都在匿名白名单里，
 * 并由 {@code AnonRateLimitFilter} 按 IP 频控兜底。
 *
 * <p><b>本期通道默认关闭</b>：{@code /channel} 会明确告诉前端"为什么不能用"，
 * 前端据此锁定入口；{@code /send} 在未配置时直接返回同一句原因，
 * 不会假装发送成功。
 */
@Tag(name = "认证-短信验证码", description = "通道状态、发送、校验（本期默认锁定）")
@RestController
@RequestMapping("/api/auth/sms")
public class SmsController {

    private final SmsCodeService service;

    public SmsController(SmsCodeService service) {
        this.service = service;
    }

    @Operation(summary = "短信通道状态",
            description = "configured=false 时前端锁定短信入口，reason 为展示给用户的原因")
    @GetMapping("/channel")
    public R<SmsDtos.ChannelVO> channel() {
        return R.ok(service.channel());
    }

    @Operation(summary = "发送验证码",
            description = "同手机号同场景 60 秒冷却、每日上限；通道未接入时返回明确原因")
    @PostMapping("/send")
    public R<SmsDtos.SendResult> send(@RequestBody SmsDtos.SendRequest req, HttpServletRequest http) {
        return R.ok(service.send(req == null ? null : req.phone(),
                req == null ? null : req.scene(), clientIp(http)));
    }

    @Operation(summary = "校验验证码", description = "只校验不消费；错误 5 次作废")
    @PostMapping("/verify")
    public R<SmsDtos.VerifyResult> verify(@RequestBody SmsDtos.VerifyRequest req) {
        return R.ok(service.verify(req == null ? null : req.phone(),
                req == null ? null : req.scene(), req == null ? null : req.code()));
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
