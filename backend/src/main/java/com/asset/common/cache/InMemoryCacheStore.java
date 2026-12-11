package com.asset.common.cache;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 单机内存实现（默认）。
 *
 * <p>行为与改造前的 {@code ConcurrentHashMap} 完全一致，只是加上了 TTL 与容量上限：
 * 没有 TTL 的缓存迟早会变成内存泄漏（验证码、限流窗口、空闲计时都是"写过就忘"的数据）。
 *
 * <p>容量保护：超过 {@code maxEntries} 时按"先清过期、再丢最旧"处理——
 * 宁可让极少数用户重试一次，也不让内存无上限增长。
 */
public class InMemoryCacheStore implements CacheStore {

    private record Entry(String value, long expireAt) {
        boolean expired(long now) {
            return expireAt > 0 && now > expireAt;
        }
    }

    private static final int DEFAULT_MAX_ENTRIES = 20_000;

    private final Map<String, Entry> store = new ConcurrentHashMap<>();
    private final int maxEntries;

    public InMemoryCacheStore() {
        this(DEFAULT_MAX_ENTRIES);
    }

    public InMemoryCacheStore(int maxEntries) {
        this.maxEntries = Math.max(100, maxEntries);
    }

    @Override
    public Optional<String> get(String key) {
        Entry entry = store.get(key);
        if (entry == null) return Optional.empty();
        if (entry.expired(System.currentTimeMillis())) {
            store.remove(key, entry);
            return Optional.empty();
        }
        return Optional.of(entry.value());
    }

    @Override
    public void set(String key, String value, Duration ttl) {
        if (key == null || value == null) return;
        store.put(key, new Entry(value, expireAt(ttl)));
        purgeIfNeeded();
    }

    @Override
    public boolean setIfAbsent(String key, String value, Duration ttl) {
        if (key == null || value == null) return false;
        long now = System.currentTimeMillis();
        long expire = expireAt(ttl);
        Entry fresh = new Entry(value, expire);
        // compute 保证同一 key 的"检查 + 写入"是原子的，等价于 Redis 的 SET NX
        Entry result = store.compute(key, (k, old) ->
                old == null || old.expired(now) ? fresh : old);
        purgeIfNeeded();
        return result == fresh;
    }

    @Override
    public void delete(String key) {
        if (key != null) store.remove(key);
    }

    @Override
    public long increment(String key, Duration ttl) {
        long now = System.currentTimeMillis();
        long expire = expireAt(ttl);
        Entry updated = store.compute(key, (k, old) -> {
            if (old == null || old.expired(now)) return new Entry("1", expire);
            try {
                return new Entry(String.valueOf(Long.parseLong(old.value()) + 1), old.expireAt());
            } catch (NumberFormatException e) {
                return new Entry("1", expire);
            }
        });
        purgeIfNeeded();
        return Long.parseLong(updated.value());
    }

    @Override
    public String mode() {
        return "memory";
    }

    private long expireAt(Duration ttl) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) return 0;
        return System.currentTimeMillis() + ttl.toMillis();
    }

    private void purgeIfNeeded() {
        if (store.size() < maxEntries) return;
        long now = System.currentTimeMillis();
        store.entrySet().removeIf(e -> e.getValue().expired(now));
        if (store.size() < maxEntries) return;
        // 仍然过载：丢掉最早插入的一批（ConcurrentHashMap 不保证顺序，这里只是止损）
        int drop = store.size() - maxEntries / 2;
        store.keySet().stream().limit(Math.max(1, drop)).toList().forEach(store::remove);
    }
}
