package com.asset.security;

import com.asset.common.cache.CacheStore;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.system.entity.SecurityPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 会话与密码策略的执行点（空闲超时 + 密码轮换）。
 *
 * <p>为什么需要单独一层：这两项以前只存在于 {@code sys_security_policy} 里，
 * 页面能改、没有任何代码读它——等于给用户看了一句不会兑现的承诺。
 * 现在判定集中在这里，{@code JwtAuthenticationFilter} 每个请求调一次。
 *
 * <p>三个取舍：
 * <ul>
 *   <li><b>活跃时间不落库</b>：每个请求写一次 {@code last_active_at} 会把库打满，
 *       而"最后一次操作时间"丢了也只是重新计时，不影响安全边界。存在 {@link CacheStore} 里
 *       （`app.cache.mode=redis` 时跨实例共享），否则用户在 A 实例活跃、B 实例会按很久没动把他踢掉。</li>
 *   <li><b>只对管理员强制空闲超时</b>：策略字段本就叫"管理员会话空闲超时"，
 *       前台用户是长时间停留的浏览场景，按 30 分钟踢人不合理。</li>
 *   <li><b>密码过期只拦写操作</b>：过期后整站 403 会让人连页面都打不开、也找不到改密入口。
 *       读照常、写全拦，改密接口放行——既能强制轮换，又不制造死局。</li>
 * </ul>
 */
@Component
public class SessionGuard {

    private static final Logger log = LoggerFactory.getLogger(SessionGuard.class);

    /** 记录保留多久：远大于任何合理的 idle 配置；交给缓存的 TTL 自动回收，不用自己扫 */
    private static final Duration RETENTION = Duration.ofHours(24);
    private static final String KEY_PREFIX = "idle:";

    private final CacheStore cacheStore;

    public SessionGuard(CacheStore cacheStore) {
        this.cacheStore = cacheStore;
    }

    /**
     * 空闲是否超时。
     *
     * <p>{@code idle_minutes <= 0} 表示不启用（策略里允许配 0，就是"关掉这项"）。
     * 首次见到该账号时只登记时间、不判定——否则刚登录的第一个请求就会被踢。
     */
    public boolean idleExpired(Long accountId, SecurityPolicy policy) {
        if (accountId == null || policy == null) return false;
        int minutes = policy.getIdleMinutes() == null ? 0 : policy.getIdleMinutes();
        if (minutes <= 0) return false;

        long now = System.currentTimeMillis();
        String last = cacheStore.get(KEY_PREFIX + accountId).orElse(null);
        if (last == null) {
            // 首次见到（刚登录 / 记录随 TTL 过期）：登记并放行，避免一进来就被踢
            touch(accountId);
            return false;
        }
        long idleMillis = now - parseLong(last, now);
        if (idleMillis <= minutes * 60_000L) return false;

        // 超时后清掉记录：下次登录重新计时，不会一进来就被判定超时
        cacheStore.delete(KEY_PREFIX + accountId);
        log.info("账号 {} 空闲 {} 分钟（策略 {} 分钟），会话已失效",
                accountId, idleMillis / 60_000L, minutes);
        return true;
    }

    public void touch(Long accountId) {
        if (accountId == null) return;
        cacheStore.set(KEY_PREFIX + accountId, String.valueOf(System.currentTimeMillis()), RETENTION);
    }

    /** 主动登出 / 改密后调用，避免同一账号残留旧时间戳 */
    public void forget(Long accountId) {
        if (accountId != null) cacheStore.delete(KEY_PREFIX + accountId);
    }

    /**
     * 密码到期时间。
     *
     * @return {@code null} 表示不启用（策略 0 或没有任何时间基准）
     */
    public LocalDateTime passwordExpireAt(SysUser user, SecurityPolicy policy) {
        if (user == null || policy == null) return null;
        int maxAge = policy.getPasswordMaxAgeDays() == null ? 0 : policy.getPasswordMaxAgeDays();
        if (maxAge <= 0) return null;
        // 老库没有 password_changed_at：回退到注册时间，而不是判成"已过期"
        LocalDateTime base = user.getPasswordChangedAt() != null
                ? user.getPasswordChangedAt()
                : user.getCreatedAt();
        return base == null ? null : base.plusDays(maxAge);
    }

    public boolean passwordExpired(SysUser user, SecurityPolicy policy) {
        LocalDateTime expireAt = passwordExpireAt(user, policy);
        return expireAt != null && LocalDateTime.now().isAfter(expireAt);
    }

    /** 缓存里的值被外部改坏时按"现在"处理：宁可少踢一次，也不要因解析异常让请求 500 */
    private long parseLong(String value, long fallback) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
