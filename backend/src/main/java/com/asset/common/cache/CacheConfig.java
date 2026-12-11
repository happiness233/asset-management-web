package com.asset.common.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 缓存实现的选择（`app.cache.mode`）。
 *
 * <p>默认 `memory`：单机部署无需额外安装 Redis，测试也简单。
 * 多实例部署时设 `redis`，验证码、限流、空闲计时、任务锁才会跨进程共享。
 *
 * <p><b>Redis 自检失败不阻止启动</b>：配置错了（密码/端口）如果直接 fail-fast，
 * 整个站点起不来；这里记 ERROR 并降级到内存，同时把 `mode()` 暴露在启动日志里，
 * 运维一眼能看出"以为开了 Redis，其实是单机"。
 */
@Configuration
public class CacheConfig {

    private static final Logger log = LoggerFactory.getLogger(CacheConfig.class);

    @Bean
    public CacheStore cacheStore(
            @Value("${app.cache.mode:memory}") String mode,
            @Value("${app.cache.redis.host:127.0.0.1}") String host,
            @Value("${app.cache.redis.port:6379}") int port,
            @Value("${app.cache.redis.password:}") String password,
            @Value("${app.cache.redis.database:0}") int database,
            @Value("${app.cache.redis.timeout-ms:1000}") int timeoutMs,
            @Value("${app.cache.key-prefix:asset:}") String keyPrefix) {

        if ("redis".equalsIgnoreCase(mode)) {
            RedisCacheStore store = new RedisCacheStore(host, port, password, database, timeoutMs, keyPrefix);
            if (store.ping()) {
                log.info("缓存模式：redis（{}:{}，库 {}，前缀 {}）", host, port, database, keyPrefix);
                return store;
            }
            log.error("缓存模式配置为 redis 但连接失败，已降级为单机内存——"
                    + "多实例下验证码/限流/空闲超时/任务锁不会共享，请检查 Redis 配置");
        } else {
            log.info("缓存模式：memory（单机；多实例部署请改用 redis）");
        }
        return new InMemoryCacheStore();
    }
}
