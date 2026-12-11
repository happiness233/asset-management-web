package com.asset.common.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

/**
 * 极简 Redis 客户端（RESP2，一命令一连接）。
 *
 * <p><b>为什么不引 spring-boot-starter-data-redis</b>：本项目构建环境离线，
 * 本地仓库只有 Boot 2.6 版 starter（Spring 5 / javax），和当前 Boot 3.2（jakarta）不兼容；
 * 而这里只需要 5 个命令（GET / SET / SET NX / DEL / INCR + PEXPIRE），
 * 手写 RESP 一百多行就够，反而少了版本耦合。
 *
 * <p>三个工程取舍：
 * <ul>
 *   <li><b>一命令一连接</b>：这些东西（验证码、限流、任务锁）都是每秒几次的量级，
 *       连接池带来的复杂度不值得。真要高并发，换 Lettuce 只需替换本类；</li>
 *   <li><b>失败降级到本地内存</b>：Redis 抖动时如果直接抛异常，全站登录/注册会一起挂。
 *       这里降级成单机行为（并限流告警），至少功能可用；多实例下可能偶尔验证码失效，
 *       属于"降级可接受、崩溃不可接受"的取舍；</li>
 *   <li><b>不做 Lua 脚本</b>：释放锁用 GET 比对 + DEL，理论上存在「刚好过期」的竞态，
 *       而本项目的定时任务全部幂等，重复执行只多一点耗时。若将来锁保护的也不再幂等，
 *       必须换成 Lua/Redisson。</li>
 * </ul>
 */
public class RedisCacheStore implements CacheStore {

    private static final Logger log = LoggerFactory.getLogger(RedisCacheStore.class);

    private final String host;
    private final int port;
    private final String password;
    private final int database;
    private final int timeoutMs;
    private final String keyPrefix;

    /** Redis 不可用时的兜底：保证功能降级而不是整站 500 */
    private final InMemoryCacheStore fallback = new InMemoryCacheStore(5_000);
    private volatile long lastWarnAt = 0;

    public RedisCacheStore(String host, int port, String password, int database,
                           int timeoutMs, String keyPrefix) {
        this.host = host;
        this.port = port;
        this.password = password == null || password.isBlank() ? null : password;
        this.database = Math.max(0, database);
        this.timeoutMs = Math.max(200, timeoutMs);
        this.keyPrefix = keyPrefix == null ? "" : keyPrefix;
    }

    @Override
    public Optional<String> get(String key) {
        try (Conn conn = connect()) {
            String reply = conn.command("GET", full(key));
            return reply == null ? Optional.empty() : Optional.of(reply);
        } catch (Exception e) {
            degrade("GET", e);
            return fallback.get(key);
        }
    }

    @Override
    public void set(String key, String value, Duration ttl) {
        try (Conn conn = connect()) {
            if (ttl != null && !ttl.isZero() && !ttl.isNegative()) {
                conn.command("SET", full(key), value, "PX", String.valueOf(ttl.toMillis()));
            } else {
                conn.command("SET", full(key), value);
            }
        } catch (Exception e) {
            degrade("SET", e);
            fallback.set(key, value, ttl);
        }
    }

    @Override
    public boolean setIfAbsent(String key, String value, Duration ttl) {
        try (Conn conn = connect()) {
            String reply = ttl != null && !ttl.isZero() && !ttl.isNegative()
                    ? conn.command("SET", full(key), value, "PX", String.valueOf(ttl.toMillis()), "NX")
                    : conn.command("SET", full(key), value, "NX");
            return reply != null;
        } catch (Exception e) {
            degrade("SET NX", e);
            return fallback.setIfAbsent(key, value, ttl);
        }
    }

    @Override
    public void delete(String key) {
        try (Conn conn = connect()) {
            conn.command("DEL", full(key));
        } catch (Exception e) {
            degrade("DEL", e);
            fallback.delete(key);
        }
    }

    @Override
    public long increment(String key, Duration ttl) {
        try (Conn conn = connect()) {
            String reply = conn.command("INCR", full(key));
            long value = reply == null ? 0 : Long.parseLong(reply);
            // 只在首次创建时设置窗口，后续请求不再续期（固定窗口而不是滑动窗口）
            if (value == 1 && ttl != null && !ttl.isZero() && !ttl.isNegative()) {
                conn.command("PEXPIRE", full(key), String.valueOf(ttl.toMillis()));
            }
            return value;
        } catch (Exception e) {
            degrade("INCR", e);
            return fallback.increment(key, ttl);
        }
    }

    @Override
    public String mode() {
        return "redis";
    }

    /** 启动自检：连得上才算 Redis 模式真正生效 */
    public boolean ping() {
        try (Conn conn = connect()) {
            return "PONG".equalsIgnoreCase(conn.command("PING"));
        } catch (Exception e) {
            log.error("Redis 自检失败（{}:{}）：{}，将降级为单机内存", host, port, e.toString());
            return false;
        }
    }

    private String full(String key) {
        return keyPrefix + key;
    }

    private void degrade(String cmd, Exception e) {
        long now = System.currentTimeMillis();
        // 每 30 秒最多告警一次，避免 Redis 挂掉时把日志刷爆
        if (now - lastWarnAt > 30_000) {
            lastWarnAt = now;
            log.warn("Redis {} 失败，本次降级为本地内存：{}", cmd, e.toString());
        }
    }

    private Conn connect() throws IOException {
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), timeoutMs);
        socket.setSoTimeout(timeoutMs);
        Conn conn = new Conn(socket);
        if (password != null) conn.command("AUTH", password);
        if (database > 0) conn.command("SELECT", String.valueOf(database));
        return conn;
    }

    /** RESP2 最小实现：写命令数组、读一条回复 */
    private static final class Conn implements AutoCloseable {

        private final Socket socket;
        private final OutputStream out;
        private final InputStream in;

        Conn(Socket socket) throws IOException {
            this.socket = socket;
            this.out = new BufferedOutputStream(socket.getOutputStream());
            this.in = new BufferedInputStream(socket.getInputStream());
        }

        /** @return 字符串结果；nil 返回 null；整数结果转成字符串 */
        String command(String... args) throws IOException {
            StringBuilder sb = new StringBuilder();
            sb.append('*').append(args.length).append("\r\n");
            for (String arg : args) {
                byte[] bytes = arg.getBytes(StandardCharsets.UTF_8);
                sb.append('$').append(bytes.length).append("\r\n").append(arg).append("\r\n");
            }
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            return readReply();
        }

        private String readReply() throws IOException {
            int type = in.read();
            if (type < 0) throw new IOException("Redis 连接被关闭");
            String line = readLine();
            switch (type) {
                case '+':   // 简单字符串
                    return line;
                case '-':   // 错误
                    throw new IOException("Redis 错误：" + line);
                case ':':   // 整数
                    return line;
                case '$': { // 批量字符串
                    int len = Integer.parseInt(line);
                    if (len < 0) return null;
                    byte[] data = in.readNBytes(len);
                    in.read(); // 尾部 CR
                    in.read(); // 尾部 LF
                    return new String(data, StandardCharsets.UTF_8);
                }
                case '*':   // 数组（本项目不用，读到即忽略）
                    int count = Integer.parseInt(line);
                    for (int i = 0; i < count; i++) readReply();
                    return null;
                default:
                    throw new IOException("无法识别的 RESP 类型：" + (char) type);
            }
        }

        private String readLine() throws IOException {
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = in.read()) != -1) {
                if (c == '\r') {
                    in.read(); // '\n'
                    break;
                }
                sb.append((char) c);
            }
            return sb.toString();
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // 关闭失败无所谓
            }
        }
    }
}
