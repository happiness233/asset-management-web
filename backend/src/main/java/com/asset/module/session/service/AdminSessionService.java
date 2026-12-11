package com.asset.module.session.service;

import com.asset.common.cache.CacheStore;
import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.session.entity.AdminSession;
import com.asset.module.session.mapper.AdminSessionMapper;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理员服务端会话。
 *
 * <p>为什么用「SHA-256(token)」当会话 ID：
 * <ul>
 *   <li>不用改 JWT 结构（{@code tv} 版本声明之外再加 {@code sid}），
 *       过滤器拿原始 token 直接算哈希就能查到会话行；</li>
 *   <li>库里不存 token 本身，泄露会话表也不能直接拿来登录；</li>
 *   <li>升级前签发的 token 在表里没有行 → 按「老会话」放行，不会把在线用户全部踢下线。</li>
 * </ul>
 *
 * <p>三个容易做错的点：
 * <ol>
 *   <li><b>last_active_at 节流写库</b>：每请求写一次会把库打满，这里 60 秒最多落一次，
 *       中间靠 {@code SessionGuard} 的内存活跃时间判定空闲；</li>
 *   <li><b>token_version 要一起比对</b>：改密 / 封禁 / 重置密码会递增版本，
 *       那些会话行虽未显式 revoke，也必须显示成「已失效」；</li>
 *   <li><b>单会话吊销</b>：只写这一行的 revoked_at，其他设备不受影响——
 *       这是会话表相对于「token_version 一刀切」唯一多出来的能力。</li>
 * </ol>
 */
@Service
public class AdminSessionService {

    private static final Logger log = LoggerFactory.getLogger(AdminSessionService.class);

    /** 活跃时间落库节流：60 秒一次 */
    private static final long TOUCH_INTERVAL_MILLIS = 60_000L;

    private final AdminSessionMapper mapper;
    private final JdbcTemplate jdbc;
    private final CacheStore cacheStore;
    private final AdminOperationLogger operationLogger;
    private final long expireMinutes;

    public AdminSessionService(AdminSessionMapper mapper,
                               JdbcTemplate jdbc,
                               AdminOperationLogger operationLogger,
                               CacheStore cacheStore,
                               @Value("${app.jwt.expire-minutes:720}") long expireMinutes) {
        this.mapper = mapper;
        this.jdbc = jdbc;
        this.operationLogger = operationLogger;
        this.cacheStore = cacheStore;
        this.expireMinutes = expireMinutes;
    }

    // ------------------------------------------------------------------
    //  登录 / 每请求
    // ------------------------------------------------------------------

    /** 登录成功后建档（只有管理员进服务端口会话表，前台用户不需要后台会话管理） */
    public void open(SysUser user, String token, String ip, String userAgent) {
        if (user == null || !"ADMIN".equals(user.getRole())) return;
        int version = user.getTokenVersion() == null ? 0 : user.getTokenVersion();
        try {
            jdbc.update("INSERT INTO sys_admin_session"
                            + " (token_hash, account_id, admin_role, view_mode, issued_at,"
                            + "  last_active_at, expires_at, token_version, ip, user_agent)"
                            + " VALUES (?, ?, ?, 'GOVERNANCE', NOW(), NOW(),"
                            + "  DATE_ADD(NOW(), INTERVAL ? MINUTE), ?, ?, ?)",
                    sha256(token), user.getId(), user.getAdminRole(), expireMinutes,
                    version, truncate(ip, 64), truncate(userAgent, 500));
        } catch (Exception e) {
            // 会话表写失败不能把登录整个打挂（无状态 JWT 仍然可用），但要留日志
            log.warn("管理员 {} 建立会话记录失败：{}", user.getUsername(), e.toString());
        }
    }

    /**
     * 会话是否已失效。
     *
     * @return {@code false} 也包含「表里没有这一行」——升级前签发的老 token 无会话记录，
     *         按未登录拦截会造成全站掉线。
     */
    public boolean isRevoked(String token) {
        if (token == null || token.isBlank()) return false;
        List<AdminSession> rows = mapper.selectList(
                Wrappers.<AdminSession>lambdaQuery().eq(AdminSession::getTokenHash, sha256(token)));
        if (rows.isEmpty()) return false;
        AdminSession row = rows.get(0);
        return row.getRevokedAt() != null
                || (row.getExpiresAt() != null && row.getExpiresAt().isBefore(LocalDateTime.now()));
    }

    /** 每次请求打点；60 秒内只写一次库（节流标记走缓存，多实例下也不会各自写一遍） */
    public void touch(String token) {
        if (token == null || token.isBlank()) return;
        String hash = sha256(token);
        // setIfAbsent 成功才写库：失败说明别的实例或 60 秒内的自己已经打过点
        if (!cacheStore.setIfAbsent("session-touch:" + hash, "1",
                Duration.ofMillis(TOUCH_INTERVAL_MILLIS))) {
            return;
        }
        try {
            jdbc.update("UPDATE sys_admin_session SET last_active_at = NOW()"
                    + " WHERE token_hash = ? AND revoked_at IS NULL", hash);
        } catch (Exception e) {
            log.debug("会话活跃时间落库失败：{}", e.toString());
        }
    }

    /** token_version 不匹配时顺手把会话行标成失效，列表里才不会显示「幽灵在线」 */
    public void revokeByToken(String token, String reason) {
        if (token == null || token.isBlank()) return;
        try {
            jdbc.update("UPDATE sys_admin_session SET revoked_at = NOW(), revoked_reason = ?"
                    + " WHERE token_hash = ? AND revoked_at IS NULL", reason, sha256(token));
        } catch (Exception e) {
            log.debug("标记会话失效失败：{}", e.toString());
        }
    }

    /** 主动登出：只吊销当前这一条 */
    public void logout(String token) {
        revokeByToken(token, "LOGOUT");
    }

    // ------------------------------------------------------------------
    //  后台：列表与吊销
    // ------------------------------------------------------------------

    /** 在线会话列表：SYSTEM 看全平台，其他管理员只看自己的 */
    public List<Map<String, Object>> list(AdminPrincipal actor, String currentToken) {
        if (actor == null) throw BusinessException.unauthorized("登录状态已失效，请重新登录");
        String sql = "SELECT s.id, s.token_hash, s.account_id, u.username, s.admin_role,"
                + " s.ip, s.user_agent, s.issued_at, s.last_active_at, s.expires_at,"
                + " s.token_version, u.token_version AS current_version,"
                + " u.status AS user_status"
                + " FROM sys_admin_session s LEFT JOIN sys_user u ON u.id = s.account_id"
                + " WHERE s.revoked_at IS NULL"
                + " AND (s.expires_at IS NULL OR s.expires_at > NOW())"
                + (actor.isSystem() ? "" : " AND s.account_id = ?")
                + " ORDER BY s.last_active_at DESC LIMIT 100";
        String currentHash = currentToken == null ? "" : sha256(currentToken);
        List<Map<String, Object>> rows = actor.isSystem()
                ? jdbc.queryForList(sql)
                : jdbc.queryForList(sql, actor.accountId());
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("id", row.get("id"));
            vo.put("username", row.get("username"));
            vo.put("accountId", row.get("account_id"));
            vo.put("adminRole", row.get("admin_role"));
            vo.put("ip", row.get("ip"));
            vo.put("userAgent", row.get("user_agent"));
            vo.put("issuedAt", row.get("issued_at"));
            vo.put("lastActiveAt", row.get("last_active_at"));
            vo.put("expiresAt", row.get("expires_at"));
            vo.put("current", currentHash.equals(row.get("token_hash")));
            // 版本不一致 / 账号被封禁：仍展示（便于排查），但标记为已失效
            Object sessionVersion = row.get("token_version");
            Object currentVersion = row.get("current_version");
            boolean stale = differentVersion(sessionVersion, currentVersion)
                    || inactiveStatus(row.get("user_status"));
            vo.put("stale", stale);
            result.add(vo);
        }
        return result;
    }

    /** 吊销指定会话：只能踢自己，或 SYSTEM / SUPER 踢他人；SYSTEM 的会话只有 SYSTEM 能踢 */
    public void revoke(Long id, AdminPrincipal actor) {
        if (actor == null) throw BusinessException.unauthorized("登录状态已失效，请重新登录");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT s.account_id, s.admin_role, u.username FROM sys_admin_session s"
                        + " LEFT JOIN sys_user u ON u.id = s.account_id WHERE s.id = ?", id);
        if (rows.isEmpty()) throw BusinessException.notFound("会话不存在");
        Map<String, Object> row = rows.get(0);
        Long ownerId = ((Number) row.get("account_id")).longValue();
        String ownerRole = String.valueOf(row.get("admin_role"));
        assertCanRevoke(actor, ownerId, ownerRole);
        jdbc.update("UPDATE sys_admin_session SET revoked_at = NOW(), revoked_reason = ?"
                + " WHERE id = ? AND revoked_at IS NULL", "REVOKED_BY_ADMIN", id);
        operationLogger.log(actor, "管理员", "REVOKE_SESSION", "会话",
                String.valueOf(row.get("username")), "吊销管理员会话 #" + id,
                "sessionId=" + id + " accountId=" + ownerId,
                "会话有效", "会话已吊销");
    }

    /** 退出其他设备：只保留当前 token 对应的会话 */
    public int revokeOthers(AdminPrincipal actor, String currentToken) {
        if (actor == null) throw BusinessException.unauthorized("登录状态已失效，请重新登录");
        String currentHash = currentToken == null ? "" : sha256(currentToken);
        int count = jdbc.update("UPDATE sys_admin_session SET revoked_at = NOW(), revoked_reason = ?"
                        + " WHERE account_id = ? AND revoked_at IS NULL AND token_hash <> ?",
                "REVOKE_OTHERS", actor.accountId(), currentHash);
        operationLogger.log(actor, "管理员", "REVOKE_SESSION", "会话", actor.username(),
                "退出其他设备", "revoked=" + count,
                "其他设备在线", "其他设备已全部退出");
        return count;
    }

    private void assertCanRevoke(AdminPrincipal actor, Long ownerId, String ownerRole) {
        if (ownerId.equals(actor.accountId())) return;
        if (!actor.isSystem() && !actor.isSuper()) {
            throw BusinessException.forbidden("只能吊销自己的会话");
        }
        if ("SYSTEM".equals(ownerRole) && !actor.isSystem()) {
            throw BusinessException.forbidden("系统管理员的会话只有系统管理员能吊销");
        }
    }

    // ------------------------------------------------------------------

    /**
     * JDBC 对 INT / TINYINT(1) 的返回类型不统一（Integer / Long / Boolean），
     * 直接 {@code equals} 或拼字符串比较会把「1」和「true」误判成不同值，
     * 表现为所有会话都显示「已失效」。这里统一按数值语义比较。
     */
    private static boolean differentVersion(Object a, Object b) {
        if (a == null || b == null) return false;
        if (a instanceof Number x && b instanceof Number y) {
            return x.intValue() != y.intValue();
        }
        return !String.valueOf(a).equals(String.valueOf(b));
    }

    private static boolean inactiveStatus(Object status) {
        if (status == null) return false;
        if (status instanceof Number n) return n.intValue() != 1;
        if (status instanceof Boolean b) return !b;
        String v = String.valueOf(status);
        return !("1".equals(v) || "true".equalsIgnoreCase(v));
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String sha256(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
