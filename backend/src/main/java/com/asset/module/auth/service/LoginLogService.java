package com.asset.module.auth.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户登录日志。
 *
 * <p>必须用 {@code REQUIRES_NEW}：登录方法本身是事务，如果失败时抛异常，
 * 同一事务里写的"登录失败"记录会跟着一起回滚——结果就是账号治理里永远看不到失败尝试，
 * 而排查"为什么登不上"恰恰最需要这些记录。
 *
 * <p>只记分类化的失败原因（BAD_CREDENTIALS / DISABLED / LOCKED），不记密码、
 * 不记 token、不记完整证件号。
 */
@Service
public class LoginLogService {

    private final JdbcTemplate jdbc;

    public LoginLogService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(Long userId, String username, String ip, String device,
                       boolean success, String failReason) {
        String ua = device == null ? null
                : (device.length() > 500 ? device.substring(0, 500) : device);
        jdbc.update("INSERT INTO sys_user_login_log"
                        + " (user_id, username, ip, device, success, fail_reason) VALUES (?,?,?,?,?,?)",
                userId, username == null ? "" : username, ip, ua, success ? 1 : 0, failReason);
    }

    /** 最近登录记录（成功与失败都列），字段对齐前端 LoginRecord */
    public List<Map<String, Object>> recent(Long userId, int limit) {
        String sql = "SELECT login_at, ip, device, success, fail_reason FROM sys_user_login_log"
                + " WHERE user_id = ? ORDER BY login_at DESC, id DESC LIMIT " + Math.max(1, Math.min(limit, 100));
        return jdbc.query(sql, (rs, rowNum) -> {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("at", rs.getTimestamp("login_at").toLocalDateTime());
            one.put("ip", rs.getString("ip") == null ? "-" : rs.getString("ip"));
            one.put("device", rs.getString("device") == null ? "-" : rs.getString("device"));
            one.put("success", rs.getBoolean("success"));
            one.put("failReason", rs.getString("fail_reason"));
            return one;
        }, userId);
    }
}
