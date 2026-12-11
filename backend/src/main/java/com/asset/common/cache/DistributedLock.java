package com.asset.common.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 跨实例互斥锁（基于 {@link CacheStore#setIfAbsent} 的 SET NX PX）。
 *
 * <p>解决什么：定时任务在每台机器上都会触发，五个 job 虽然是幂等的，但同时跑会
 * 重复扫表、重复发站内信（提醒类尤其明显）。锁的作用是"同一时刻只有一台执行"。
 *
 * <p><b>已知边界</b>：释放锁是「GET 比对 + DEL」，不是原子的 Lua；
 * 极端情况下（TTL 恰好在此刻到期、另一台刚抢到）会误删别人的锁。之所以能接受：
 * ① 本项目的 job 全部幂等，多跑一次只是多花时间；② TTL 给了 10 分钟，
 * 远大于实际执行时间（秒级），误删概率极低。**若将来有非幂等任务，必须换 Lua 实现。**
 */
@Component
public class DistributedLock {

    private static final Logger log = LoggerFactory.getLogger(DistributedLock.class);

    private final CacheStore cacheStore;

    public DistributedLock(CacheStore cacheStore) {
        this.cacheStore = cacheStore;
    }

    /**
     * 尝试拿锁执行。
     *
     * @param name 锁名（不同业务互相隔离，如 `job:all`）
     * @param ttl  锁自动过期时间；进程崩溃也能自动释放，不会永久卡死
     * @return 未抢到锁返回 empty（调用方据此跳过）；抢到则返回任务结果
     */
    public <T> Optional<T> tryRun(String name, Duration ttl, Supplier<T> task) {
        String key = "lock:" + name;
        String token = UUID.randomUUID().toString();
        if (!cacheStore.setIfAbsent(key, token, ttl)) {
            log.debug("未抢到锁 {}（另一实例正在执行），本次跳过", name);
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(task.get());
        } finally {
            release(key, token);
        }
    }

    /** 只有仍是自己持有的锁才删除，避免误删其他实例的锁 */
    private void release(String key, String token) {
        try {
            String current = cacheStore.get(key).orElse(null);
            if (token.equals(current)) {
                cacheStore.delete(key);
            }
        } catch (Exception e) {
            log.warn("释放锁 {} 失败（等待 TTL 自动过期）：{}", key, e.toString());
        }
    }
}
