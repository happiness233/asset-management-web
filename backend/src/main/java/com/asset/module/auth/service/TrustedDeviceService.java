package com.asset.module.auth.service;

import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.admin.service.AuditActions;
import com.asset.module.admin.service.AuditTarget;
import com.asset.module.auth.entity.MfaTrustedDevice;
import com.asset.module.auth.mapper.MfaTrustedDeviceMapper;
import com.asset.module.message.entity.SysMessage;
import com.asset.module.message.mapper.SysMessageMapper;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import jakarta.servlet.http.HttpServletRequest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 动态口令的「信任设备」（v5.90）。
 *
 * <p>解决什么问题：策略要求敏感操作校验口令时，改一个管理员资料、删一条日志都要掏手机，
 * 一天下来会把二次验证变成机械动作。信任设备让**同一台浏览器**在 N 天内免码，换设备即失效。
 *
 * <p>三条安全约定：
 * <ol>
 *   <li><b>只存哈希</b>：令牌明文只在签发时返回一次，库里是 SHA-256。拖库拿不到可用令牌；</li>
 *   <li><b>必须验一次口令才能签发</b>：否则登录态被盗即可自助开通免密，等于白送；</li>
 *   <li><b>失效点明确</b>：到期、解绑口令、手动撤销、管理员改密/删除账号时一律作废。</li>
 * </ol>
 *
 * <p>令牌通过请求头 {@value #HEADER} 传递，由 {@code MfaService} 在敏感操作校验时读取——
 * 业务入口不需要感知这件事，避免每个敏感接口都要改签名。
 */
@Service
public class TrustedDeviceService {

    private static final Logger log = LoggerFactory.getLogger(TrustedDeviceService.class);
    /** 前端把令牌放在这个请求头里（仅随请求发送，不进 URL，避免落进访问日志） */
    public static final String HEADER = "X-Mfa-Device";
    private static final SecureRandom RANDOM = new SecureRandom();
    /** last_used_at 的写库节流：免密操作不该每次都产生一次 UPDATE */
    private static final long TOUCH_SECONDS = 60;

    private final MfaTrustedDeviceMapper mapper;
    private final SysMessageMapper messageMapper;
    private final AdminOperationLogger operationLogger;

    public TrustedDeviceService(MfaTrustedDeviceMapper mapper,
                                SysMessageMapper messageMapper,
                                AdminOperationLogger operationLogger) {
        this.mapper = mapper;
        this.messageMapper = messageMapper;
        this.operationLogger = operationLogger;
    }

    /** 签发：返回明文令牌（仅此一次），库里只留哈希 */
    public Map<String, Object> issue(Long accountId, int days, String label, String ip, String userAgent) {
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        LocalDateTime now = LocalDateTime.now();

        MfaTrustedDevice row = new MfaTrustedDevice();
        row.setAccountId(accountId);
        row.setTokenHash(hash(token));
        row.setDeviceLabel(label == null || label.isBlank() ? describe(userAgent) : trim(label, 120));
        row.setIp(trim(ip, 64));
        row.setLastIp(trim(ip, 64));
        row.setUserAgent(trim(userAgent, 300));
        row.setCreatedAt(now);
        row.setExpiresAt(now.plusDays(Math.max(1, Math.min(days, 90))));
        mapper.insert(row);

        // 顺手清理一周前就过期的记录，免得表无限增长（不影响正确性，纯维护）
        mapper.delete(Wrappers.<MfaTrustedDevice>lambdaQuery()
                .lt(MfaTrustedDevice::getExpiresAt, now.minusDays(7)));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", token);
        data.put("expiresAt", row.getExpiresAt());
        data.put("days", days);
        return data;
    }

    /**
     * 当前请求是否携带有效设备令牌。
     *
     * <p>用 {@link RequestContextHolder} 取请求头，业务服务不必多传一个参数；
     * 非 Web 线程（定时任务等）直接当作"没有令牌"。
     */
    public boolean verifyFromCurrentRequest(Long accountId) {
        if (accountId == null) return false;
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (!(attrs instanceof ServletRequestAttributes servlet)) return false;
        HttpServletRequest request = servlet.getRequest();
        AdminPrincipal principal = AuthContext.get();
        return verify(accountId, request.getHeader(HEADER), principal == null ? null : principal.ip());
    }

    /** 不带 IP 的校验（后台任务、单测）：只判断令牌是否有效 */
    public boolean verify(Long accountId, String rawToken) {
        return verify(accountId, rawToken, null);
    }

    public boolean verify(Long accountId, String rawToken, String currentIp) {
        if (accountId == null || rawToken == null || rawToken.isBlank()) return false;
        MfaTrustedDevice row = mapper.selectOne(Wrappers.<MfaTrustedDevice>lambdaQuery()
                .eq(MfaTrustedDevice::getTokenHash, hash(rawToken.trim()))
                .last("limit 1"));
        if (row == null) return false;
        // 令牌与当前登录账号必须对应：同一个浏览器换账号后带上一个人的令牌会走到这里
        if (row.getAccountId() == null || !row.getAccountId().equals(accountId)) {
            log.warn("设备令牌与当前账号不匹配（token 属于账号 {}，当前账号 {}），已拒绝",
                    row.getAccountId(), accountId);
            return false;
        }
        if (row.getRevokedAt() != null) return false;
        LocalDateTime now = LocalDateTime.now();
        if (row.getExpiresAt() == null || row.getExpiresAt().isBefore(now)) return false;

        if (row.getLastUsedAt() == null || row.getLastUsedAt().isBefore(now.minusSeconds(TOUCH_SECONDS))) {
            mapper.update(null, Wrappers.<MfaTrustedDevice>lambdaUpdate()
                    .eq(MfaTrustedDevice::getId, row.getId())
                    .set(MfaTrustedDevice::getLastUsedAt, now));
        }
        recordNetworkChange(accountId, row, currentIp, now);
        return true;
    }

    /**
     * 记录"同一台设备换了网络"，并通知本人。
     *
     * <p>为什么不直接拒绝：出差、切 4G、公司出口 IP 漂移都会变 IP，
     * 直接拦会把正常使用挡在门外。这里只做**留痕 + 告知**——
     * 真的被盗用时，本人能第一时间在站内信里看到"从没去过的 IP"，
     * 然后去「我的动态口令」撤销设备。发现比拦截更适合这个场景。
     */
    private void recordNetworkChange(Long accountId, MfaTrustedDevice row, String currentIp, LocalDateTime now) {
        String ip = trim(currentIp, 64);
        if (ip == null || ip.isBlank()) return;
        String before = trim(row.getLastIp() == null ? row.getIp() : row.getLastIp(), 64);
        if (ip.equals(before)) return;

        mapper.update(null, Wrappers.<MfaTrustedDevice>lambdaUpdate()
                .eq(MfaTrustedDevice::getId, row.getId())
                .set(MfaTrustedDevice::getLastIp, ip)
                .set(MfaTrustedDevice::getLastIpChangedAt, now));
        row.setLastIp(ip);

        AdminPrincipal actor = AuthContext.get();
        String label = row.getDeviceLabel() == null ? "信任设备" : row.getDeviceLabel();
        operationLogger.entry(actor, "管理员", AuditActions.MFA_DEVICE_IP_CHANGED)
                .target(AuditTarget.ADMIN, "管理员 @" + (actor == null ? "—" : actor.username()))
                .detail("信任设备「" + label + "」使用 IP 变化：" + (before == null ? "未知" : before) + " → " + ip)
                .diff(before, ip)
                .write();

        try {
            SysMessage message = new SysMessage();
            message.setUserId(accountId);
            message.setMsgType(SysMessage.TYPE_SYSTEM);
            message.setTitle("信任设备在新网络使用");
            message.setContent("你的信任设备「" + label + "」刚刚从一个新的 IP 使用（" + ip
                    + "，此前为 " + (before == null ? "未知" : before)
                    + "）。如非本人操作，请立即到「系统管理 → 管理员 → 我的动态口令」撤销该设备并修改密码。");
            message.setLink("/admin/admins");
            message.setIsRead(0);
            messageMapper.insert(message);
        } catch (Exception e) {
            log.warn("信任设备 IP 变化通知发送失败（不影响放行）：{}", e.toString());
        }
        log.info("账号 {} 的信任设备 {} 使用 IP 变化：{} -> {}", accountId, label, before, ip);
    }

    public List<Map<String, Object>> list(Long accountId) {
        return mapper.selectList(Wrappers.<MfaTrustedDevice>lambdaQuery()
                        .eq(MfaTrustedDevice::getAccountId, accountId)
                        .isNull(MfaTrustedDevice::getRevokedAt)
                        .gt(MfaTrustedDevice::getExpiresAt, LocalDateTime.now())
                        .orderByDesc(MfaTrustedDevice::getCreatedAt))
                .stream().map(row -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", row.getId());
                    item.put("label", row.getDeviceLabel());
                    item.put("ip", row.getIp());
                    item.put("lastIp", row.getLastIp());
                    item.put("ipChanged", row.getLastIp() != null && row.getIp() != null
                            && !row.getLastIp().equals(row.getIp()));
                    item.put("createdAt", row.getCreatedAt());
                    item.put("lastUsedAt", row.getLastUsedAt());
                    item.put("expiresAt", row.getExpiresAt());
                    return item;
                }).toList();
    }

    public long count(Long accountId) {
        return mapper.selectCount(Wrappers.<MfaTrustedDevice>lambdaQuery()
                .eq(MfaTrustedDevice::getAccountId, accountId)
                .isNull(MfaTrustedDevice::getRevokedAt)
                .gt(MfaTrustedDevice::getExpiresAt, LocalDateTime.now()));
    }

    /** 撤销单台（只能撤自己的） */
    public boolean revoke(Long accountId, Long id, String reason) {
        int changed = mapper.update(null, Wrappers.<MfaTrustedDevice>lambdaUpdate()
                .eq(MfaTrustedDevice::getId, id)
                .eq(MfaTrustedDevice::getAccountId, accountId)
                .isNull(MfaTrustedDevice::getRevokedAt)
                .set(MfaTrustedDevice::getRevokedAt, LocalDateTime.now())
                .set(MfaTrustedDevice::getRevokedReason, reason));
        return changed > 0;
    }

    /** 撤销全部（解绑口令、改密、删除账号时调用） */
    public int revokeAll(Long accountId, String reason) {
        if (accountId == null) return 0;
        int changed = mapper.update(null, Wrappers.<MfaTrustedDevice>lambdaUpdate()
                .eq(MfaTrustedDevice::getAccountId, accountId)
                .isNull(MfaTrustedDevice::getRevokedAt)
                .set(MfaTrustedDevice::getRevokedAt, LocalDateTime.now())
                .set(MfaTrustedDevice::getRevokedReason, reason));
        if (changed > 0) {
            log.info("账号 {} 的 {} 台信任设备已撤销：{}", accountId, changed, reason);
        }
        return changed;
    }

    // ------------------------------------------------------------------

    private static String hash(String token) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** 从 UA 里抠一个能认出来的设备名，纯展示用 */
    private static String describe(String ua) {
        if (ua == null || ua.isBlank()) return "未知设备";
        String browser = ua.contains("Edg/") ? "Edge"
                : ua.contains("Chrome/") ? "Chrome"
                : ua.contains("Firefox/") ? "Firefox"
                : ua.contains("Safari/") ? "Safari" : "浏览器";
        String os = ua.contains("Windows") ? "Windows"
                : ua.contains("Mac OS") ? "macOS"
                : ua.contains("Android") ? "Android"
                : ua.contains("iPhone") ? "iOS"
                : ua.contains("Linux") ? "Linux" : "";
        return (browser + (os.isEmpty() ? "" : " · " + os)).trim();
    }

    private static String trim(String text, int max) {
        if (text == null) return null;
        String value = text.trim();
        return value.length() <= max ? value : value.substring(0, max);
    }
}
