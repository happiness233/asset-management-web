package com.asset.module.cs.service;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 客服工单的 SSE 提醒通道（v5.83）。
 *
 * <p><b>只推元数据，不推正文</b>：事件里只有 event / ticketId / at。
 * 前端收到后回 REST 拉列表与详情，内部备注的过滤仍然只有服务端详情接口一处判断——
 * 这样即便推送被误听，也不会把 internal_only 内容送到用户端。
 *
 * <p><b>为什么必须有心跳</b>：浏览器单域名只有 6 个并发连接，SSE 是长连接。
 * 页面一跳转，旧连接在浏览器侧就废了，但服务端要等到下一次写失败才知道——
 * 没有心跳时只能等 5 分钟超时，期间用户来回切几次页面就会把连接池占满，
 * 表现是"列表一直在转圈、接口一个都不返回"。所以每 20 秒发一个注释帧，
 * 写失败立刻回收，连接池不会被僵尸连接吃掉。
 *
 * <p>当前是进程内广播：本机单实例、访问量小，够用。
 * 多实例部署时需要把 publish 换成 Redis pub/sub 广播（CacheStore 目前不支持订阅），
 * 前端无需改动。
 */
@Service
public class CsSseService {

    private static final Logger log = LoggerFactory.getLogger(CsSseService.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** 连接 5 分钟；前端每 55 秒主动重连一次，避免中间代理 idle 超时 */
    private static final long TIMEOUT = 5 * 60 * 1000L;
    /** 心跳间隔：太长会让僵尸连接占着浏览器连接池，太短纯浪费 */
    private static final long HEARTBEAT_SECONDS = 20;

    public record CsEvent(String type, Long ticketId, String at) {
        public static CsEvent of(String type, Long ticketId) {
            return new CsEvent(type, ticketId, LocalDateTime.now().format(STAMP));
        }
    }

    public static final String NEW_TICKET = "NEW_TICKET";
    public static final String MESSAGE = "MESSAGE";
    public static final String STATUS = "STATUS";

    private final Map<Long, Set<SseEmitter>> byUser = new ConcurrentHashMap<>();
    private final Set<SseEmitter> admins = ConcurrentHashMap.newKeySet();
    /** 心跳要覆盖全部连接，所以另存一份；回收时从这里统一删 */
    private final Set<SseEmitter> all = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService heartbeat =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "cs-sse-heartbeat");
                t.setDaemon(true);
                return t;
            });

    @PostConstruct
    void startHeartbeat() {
        heartbeat.scheduleAtFixedRate(this::ping,
                HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);
    }

    @PreDestroy
    void stopHeartbeat() {
        heartbeat.shutdownNow();
    }

    /** 用户订阅：一条连接只属于一个账号，按 token 取到的 accountId 归属 */
    public SseEmitter subscribeUser(Long accountId) {
        SseEmitter emitter = new SseEmitter(TIMEOUT);
        byUser.computeIfAbsent(accountId, k -> ConcurrentHashMap.newKeySet()).add(emitter);
        all.add(emitter);
        onDone(emitter, () -> {
            all.remove(emitter);
            Set<SseEmitter> set = byUser.get(accountId);
            if (set != null) {
                set.remove(emitter);
                if (set.isEmpty()) byUser.remove(accountId);
            }
        });
        hello(emitter);
        return emitter;
    }

    /** 坐席订阅：只推"有更新"，具体能看哪些工单仍由 REST 列表的 scopeRegions 决定 */
    public SseEmitter subscribeAdmin() {
        SseEmitter emitter = new SseEmitter(TIMEOUT);
        admins.add(emitter);
        all.add(emitter);
        onDone(emitter, () -> {
            all.remove(emitter);
            admins.remove(emitter);
        });
        hello(emitter);
        return emitter;
    }

    /** 事务提交后再推，避免回滚后前端拿到假提醒 */
    public void publishAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    public void notifyUser(Long userId, CsEvent event) {
        if (userId == null) return;
        Set<SseEmitter> set = byUser.get(userId);
        if (set == null || set.isEmpty()) return;
        log.debug("SSE 用户提醒 accountId={} event={}", userId, event.type());
        set.forEach(e -> send(e, event));
    }

    public void notifyAdmins(CsEvent event) {
        if (admins.isEmpty()) return;
        log.debug("SSE 坐席提醒 event={} ticket={}", event.type(), event.ticketId());
        admins.forEach(e -> send(e, event));
    }

    /** 心跳：写失败说明对端已经走了（页面跳转/关标签），立刻回收连接 */
    private void ping() {
        if (all.isEmpty()) return;
        for (SseEmitter emitter : all) {
            try {
                // 注释帧不会被前端解析成事件，只用于保活与探测
                synchronized (emitter) {
                    emitter.send(SseEmitter.event().comment("ping"));
                }
            } catch (Exception e) {
                drop(emitter, e);
            }
        }
    }

    private void hello(SseEmitter emitter) {
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().name("hello").data("connected"));
            }
        } catch (Exception e) {
            drop(emitter, e);
        }
    }

    private void send(SseEmitter emitter, CsEvent event) {
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().name("cs").data(event));
            }
        } catch (Exception e) {
            drop(emitter, e);
        }
    }

    /**
     * 回收单个连接。心跳和推送可能同时发现同一个连接已死，
     * 这里用 remove 的返回值保证只 complete 一次。
     */
    private void drop(SseEmitter emitter, Exception cause) {
        if (!all.remove(emitter)) return;
        admins.remove(emitter);
        byUser.values().forEach(set -> set.remove(emitter));
        byUser.entrySet().removeIf(entry -> entry.getValue().isEmpty());
        try {
            emitter.completeWithError(cause);
        } catch (Exception ignored) {
            // 已经结束的 emitter 再 complete 会抛，忽略
        }
        log.debug("SSE 连接已回收：{}", cause.getMessage());
    }

    private void onDone(SseEmitter emitter, Runnable cleanup) {
        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> {
            cleanup.run();
            try {
                emitter.complete();
            } catch (Exception ignored) {
                // 已结束
            }
        });
        emitter.onError(e -> cleanup.run());
    }
}
