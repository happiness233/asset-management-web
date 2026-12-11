package com.asset.common.cache;

import java.time.Duration;
import java.util.Optional;

/**
 * 进程外可共享的小对象缓存（验证码、限流计数、空闲计时、任务锁）。
 *
 * <p>为什么要抽这一层：这几样东西原先都是 {@link java.util.concurrent.ConcurrentHashMap}，
 * 单机能跑，一旦部署两台就全部失真——验证码在 A 机签发、请求落到 B 机就"已失效"；
 * 限流各算各的等于额度翻倍；空闲超时在 A 活跃、B 会把人踢掉；定时任务两台同时跑。
 *
 * <p>两种实现：
 * <ul>
 *   <li>{@link InMemoryCacheStore}：默认，适用于单机部署；</li>
 *   <li>{@link RedisCacheStore}：`app.cache.mode=redis` 时启用，零第三方依赖的极简 RESP 客户端。</li>
 * </ul>
 *
 * <p>约定：所有 key 由调用方带业务前缀（如 `captcha:`、`rate:`、`idle:`），
 * 实现层再统一加 `app.cache.key-prefix`，方便同一 Redis 多环境共用。
 */
public interface CacheStore {

    Optional<String> get(String key);

    void set(String key, String value, Duration ttl);

    /** SET NX：返回 true 表示抢到（用于限流窗口创建、任务锁） */
    boolean setIfAbsent(String key, String value, Duration ttl);

    void delete(String key);

    /**
     * 自增并按需设置过期时间（计数窗口）。
     *
     * <p>必须原子：先 get 再 set 会让并发请求少算次数，限流就不准了。
     *
     * @param ttl 仅在该 key 首次创建时生效（窗口固定，不随请求滑动）
     * @return 自增后的值
     */
    long increment(String key, Duration ttl);

    /** 实现标识：memory / redis，用于启动日志与运维确认 */
    String mode();
}
