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
import com.asset.security.AuthCookie;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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
    private final AuthCookie authCookie;

    public AuthController(AuthService authService, AuthCookie authCookie) {
        this.authService = authService;
        this.authCookie = authCookie;
    }

    @Operation(summary = "登录", description = "账号密码登录，成功后返回账号信息并下发 httpOnly Cookie")
    @PostMapping("/login")
    public R<LoginResponse> login(@Valid @RequestBody LoginRequest request,
                                  HttpServletRequest http, HttpServletResponse response) {
        LoginResponse result = authService.login(
                request.getUsername(),
                request.getPassword(),
                clientIp(http),
                http.getHeader("User-Agent"));
        authCookie.write(response, result.token());
        return R.ok(result);
    }

    @Operation(summary = "注册", description = "个人自助注册 / 企业凭邀请码注册，成功后下发 httpOnly Cookie")
    @PostMapping("/register")
    public R<LoginResponse> register(@Valid @RequestBody RegisterRequest request, HttpServletResponse response) {
        LoginResponse result = authService.register(request);
        authCookie.write(response, result.token());
        return R.ok(result);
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
     * 退出登录：写同名 Cookie 覆盖为 Max-Age=0，让浏览器立即删除凭证。
     *
     * <p>管理员会话的服务端吊销仍由前端单独调 {@code /api/admin/sessions/logout} 完成。
     * 这里只负责清浏览器侧凭证；JWT 本身无状态，清掉 Cookie 后即无法再自动携带。
     */
    @Operation(summary = "退出登录")
    @PostMapping("/logout")
    public R<Void> logout(HttpServletResponse response) {
        authCookie.clear(response);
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
