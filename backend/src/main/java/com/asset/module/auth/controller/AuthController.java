package com.asset.module.auth.controller;

import com.asset.common.api.R;
import com.asset.common.exception.BusinessException;
import com.asset.module.auth.dto.AvailableVO;
import com.asset.module.auth.dto.CaptchaVO;
import com.asset.module.auth.dto.CaptchaVerifyRequest;
import com.asset.module.auth.dto.LoginRequest;
import com.asset.module.auth.dto.LoginResponse;
import com.asset.module.auth.dto.RegisterRequest;
import com.asset.module.auth.dto.UserVO;
import com.asset.module.auth.service.AuthService;
import com.asset.security.AuthContext;
import com.asset.security.AdminPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 认证接口（切片 1）。
 *
 * <p>只有 {@code POST /api/auth/login} 是公开的；{@code /me} 与 {@code /logout}
 * 需要有效 token，由 {@code SecurityConfig} 的授权规则兜住。
 */
@Tag(name = "认证", description = "登录、当前用户、退出")
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @Operation(summary = "登录", description = "账号密码登录，成功后返回 JWT 与账号信息")
    @PostMapping("/login")
    public R<LoginResponse> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        return R.ok(authService.login(
                request.getUsername(),
                request.getPassword(),
                clientIp(http),
                http.getHeader("User-Agent")));
    }

    @Operation(summary = "注册", description = "个人自助注册 / 企业凭邀请码注册，成功后直接返回 token")
    @PostMapping("/register")
    public R<LoginResponse> register(@Valid @RequestBody RegisterRequest request, HttpServletRequest http) {
        return R.ok(authService.register(request));
    }

    @Operation(summary = "图形验证码", description = "返回图片（data URL）与一次性 id，答案只在服务端")
    @GetMapping("/captcha")
    public R<CaptchaVO> captcha() {
        return R.ok(authService.issueCaptcha());
    }

    @Operation(summary = "校验图形验证码", description = "失焦即时校验，不销毁验证码")
    @PostMapping("/captcha/verify")
    public R<Map<String, Object>> verifyCaptcha(@Valid @RequestBody CaptchaVerifyRequest request) {
        String error = authService.checkCaptcha(request.id(), request.code());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("valid", error == null);
        body.put("message", error == null ? "验证通过" : error);
        return R.ok(body);
    }

    @Operation(summary = "用户名是否可用")
    @GetMapping("/username-available")
    public R<AvailableVO> usernameAvailable(@RequestParam String username) {
        return R.ok(authService.usernameAvailable(username));
    }

    @Operation(summary = "手机号是否可用")
    @GetMapping("/phone-available")
    public R<AvailableVO> phoneAvailable(@RequestParam String phone) {
        return R.ok(authService.phoneAvailable(phone));
    }

    @Operation(summary = "企业邀请码是否可用")
    @GetMapping("/invite-code")
    public R<AvailableVO> inviteCode(@RequestParam String code) {
        return R.ok(authService.inviteCodeAvailable(code));
    }

    @Operation(summary = "当前登录用户", description = "按 token 返回最新账号资料，用于刷新页面后恢复登录态")
    @GetMapping("/me")
    public R<UserVO> me() {
        AdminPrincipal principal = AuthContext.get();
        if (principal == null) {
            throw BusinessException.unauthorized("登录状态已失效，请重新登录");
        }
        return R.ok(authService.me(principal.accountId()));
    }

    /**
     * 退出登录。
     *
     * <p>JWT 无状态，服务端没有会话可销毁——真正的失效靠前端丢弃 token。
     * 保留该接口是为了：① 前端统一调用、不必判断当前是哪种鉴权模式；
     * ② 将来若引入 token 黑名单 / token_version，直接在这里实现，前端无需改动。
     */
    @Operation(summary = "退出登录")
    @PostMapping("/logout")
    public R<Void> logout() {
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
