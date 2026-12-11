package com.asset.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * 密码编码器。
 *
 * <p>为什么单独一个配置类：{@code SecurityConfig} 需要注入 JWT 过滤器，
 * 而过滤器 → AuthService → PasswordEncoder 又依赖 SecurityConfig 里的 Bean，
 * 放在同一个类里会形成构造器循环依赖（启动即失败）。
 * 把 PasswordEncoder 独立出来，依赖方向就变成单向的。
 */
@Configuration
public class PasswordEncoderConfig {

    /**
     * BCrypt。数据库中的密码哈希由本算法生成（强度 10），
     * 更换算法会导致历史密码全部失效，必须同时提供迁移方案。
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
