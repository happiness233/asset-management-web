package com.asset.config;

import com.asset.security.JwtAuthenticationFilter;
import com.asset.security.RestAuthHandlers;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

/**
 * 安全配置（S3 第一段：JWT 接入）。
 *
 * <p>放行规则：
 * <ul>
 *   <li>{@code /api/health}、{@code POST /api/auth/login}：完全公开</li>
 *   <li>{@code /api/portal/**}：前台只读接口公开（GET），写操作需登录</li>
 *   <li>{@code /files/**}：上传文件的静态访问</li>
 *   <li>{@code /api/admin/**}：需 ADMIN 角色，再由 {@code AdminPermissionInterceptor} 按注解裁决</li>
 *   <li>其余请求：需登录</li>
 * </ul>
 *
 * <p>{@code /api/auth/me}、{@code /api/auth/logout} **不**在放行名单里：
 * 它们必须带有效 token，否则前端无法通过它们判断"登录态是否还有效"。
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    /** 无需登录即可访问的路径 */
    private static final String[] PUBLIC_PATHS = {
            "/api/health",
            // 注册链路：验证码、注册、三个可用性预检都必须匿名可访问，
            // 但仍只放行这几个具体路径，不用 /api/auth/** 整段放开
            "/api/auth/login",
            "/api/auth/register",
            "/api/auth/captcha",
            "/api/auth/captcha/verify",
            "/api/auth/username-available",
            "/api/auth/phone-available",
            "/api/auth/invite-code",
            // 被封禁账号拿不到 token，申诉入口必须匿名；靠本人用户名+密码证明身份
            "/api/auth/unban-request",
            // 忘记密码：登录不了的人也要能提交与重置，靠申请编号+手机后四位+一次性重置码自证
            "/api/auth/password-reset/request",
            "/api/auth/password-reset/status",
            "/api/auth/password-reset/confirm",
            // 手机验证码自助重置：同样匿名，靠验证码 + 一次性票据自证
            "/api/auth/password-reset/sms/send",
            "/api/auth/password-reset/sms/verify",
            "/api/auth/password-reset/sms/confirm",
            // SYSTEM 被锁死时的双人离线恢复入口（匿名，靠恢复码 + 另一名 SUPER 的密码证明）
            "/api/auth/recover-system",
            // 短信验证码：注册/登录前/找回密码的人还没有 token；
            // 通道状态接口匿名是为了让登录页也能据此锁定入口并显示原因
            // 账号类型展示配置：注册页登录前就要读，纯展示不含权限逻辑
            "/api/auth/account-profiles",
            "/api/auth/sms/channel",
            "/api/auth/sms/send",
            "/api/auth/sms/verify",
            "/files/**",
            // 行政区划是国标公开数据：注册页/筛选器在未登录时就要用
            "/api/regions/**",
            "/v3/api-docs/**",
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/webjars/**",
            "/error"
    };

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final RestAuthHandlers restAuthHandlers;

    public SecurityConfig(JwtAuthenticationFilter jwtAuthenticationFilter, RestAuthHandlers restAuthHandlers) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
        this.restAuthHandlers = restAuthHandlers;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                // 前后端分离 + Token 鉴权，关闭 CSRF
                .csrf(csrf -> csrf.disable())
                // 跨域交由下面的 corsConfigurationSource 处理
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                // 无状态：不创建 HttpSession
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // 关闭默认表单登录与 HTTP Basic，未认证统一走 JSON 出口
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable())
                // 401 / 403 返回统一响应体，而不是 Spring 的默认页面
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(restAuthHandlers.entryPoint())
                        .accessDeniedHandler(restAuthHandlers.deniedHandler()))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(PUBLIC_PATHS).permitAll()
                        // 个人中心接口（我的意向 / 我的认证 / 我的发布）即使只有 GET 也要登录：
                        // 放在下一行"前台只读接口公开"之前，否则 /api/portal/my/** 会被整体放行
                        .requestMatchers("/api/portal/my/**").authenticated()
                        .requestMatchers("/api/cs/**").authenticated()
                        // 前台只读接口公开访问
                        .requestMatchers(HttpMethod.GET, "/api/portal/**").permitAll()
                        // 后台接口需管理员
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated()
                )
                // JWT 过滤器必须在用户名密码过滤器之前：它负责把 token 变成身份
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    /**
     * 跨域配置：开发环境允许前端 dev server（默认 5173）访问。
     * 生产环境由 Nginx 同域反向代理，一般不需要跨域。
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOriginPatterns(List.of(
                "http://localhost:*",
                "http://127.0.0.1:*"
        ));
        config.setAllowedMethods(Arrays.asList("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
