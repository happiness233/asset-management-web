package com.asset.module.auth.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 登录失败限流（IP 维度）。
 *
 * <p>为什么还要这一层：{@code sys_user} 上的「连续失败 5 次锁 10 分钟」是**账号维度**的，
 * 它挡不住两种攻击：
 * <ul>
 *   <li>拿一个密码去撞一堆用户名（每个账号只失败 1 次，账号锁定永远不触发）；</li>
 *   <li>对不存在的用户名爆破——没有 user 行，计数根本没地方落。</li>
 * </ul>
 * 所以再按来源 IP 加一道窗口限流，统计口径直接复用 {@code sys_user_login_log}
 * （失败记录与账号是否存在无关，不存在的用户名也会落一条），不引入新表、重启不丢。
 *
 * <p>阈值取 {@code max_failed_attempts × 4}（且不低于 20）/ {@code lock_minutes} 窗口：
 * 足够容忍办公室 NAT 后面几个人各输错几次，又能把脚本爆破压到每分钟个位数。
 * 反过来**不按用户名限流**——那会变成"知道对方账号就能把他锁死"的拒绝服务。
 */
@Service
public class LoginThrottleService {

    /** 单 IP 窗口内失败次数下限：政策配得过小时也要留出正常人打错字的空间 */
    private static final int MIN_IP_LIMIT = 20;

    private final JdbcTemplate jdbc;

    public LoginThrottleService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 该 IP 在窗口内的失败次数（含不存在的用户名） */
    public int failuresOfIp(String ip, int windowMinutes) {
        if (ip == null || ip.isBlank()) return 0;
        int minutes = windowMinutes <= 0 ? 10 : windowMinutes;
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user_login_log"
                        + " WHERE ip = ? AND success = 0"
                        + " AND login_at > DATE_SUB(NOW(), INTERVAL ? MINUTE)",
                Integer.class, ip, minutes);
        return count == null ? 0 : count;
    }

    /** 单 IP 窗口内允许的失败次数 */
    public int ipLimit(int maxFailedAttempts) {
        int base = maxFailedAttempts <= 0 ? 5 : maxFailedAttempts;
        return Math.max(MIN_IP_LIMIT, base * 4);
    }

    /** 还剩多少分钟解锁（用于提示文案，向上取整避免"请 0 分钟后再试"） */
    public long minutesUntilRetry(String ip, int windowMinutes) {
        int minutes = windowMinutes <= 0 ? 10 : windowMinutes;
        java.sql.Timestamp oldest = jdbc.query(
                "SELECT MIN(login_at) FROM sys_user_login_log"
                        + " WHERE ip = ? AND success = 0"
                        + " AND login_at > DATE_SUB(NOW(), INTERVAL ? MINUTE)",
                rs -> rs.next() ? rs.getTimestamp(1) : null, ip, minutes);
        if (oldest == null) return 1;
        long passedSeconds = (System.currentTimeMillis() - oldest.getTime()) / 1000;
        long left = minutes * 60L - passedSeconds;
        return Math.max(1, (left + 59) / 60);
    }
}
