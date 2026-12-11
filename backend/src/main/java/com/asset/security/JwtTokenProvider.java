package com.asset.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.util.Date;
import java.util.UUID;

/**
 * JWT 签发与解析（HS256，无状态）。
 *
 * <p>设计取舍：
 * <ul>
 *   <li><b>token 里只放身份标识</b>（accountId / username / role），权限点一律请求时查库。
 *       把 permissions 写进 token 会导致「后台收回了权限，用户还能用旧 token 操作」；
 *   <li><b>不做服务端会话表</b>：本项目当前不要求「改密即踢下线」，
 *       需要强退时改用 {@code account.token_version} 递增方案（见 docs/06 §9.7）；
 *   <li><b>密钥必须来自环境变量</b>：默认值仅供本地开发，生产未覆盖则启动日志告警。
 * </ul>
 */
@Component
public class JwtTokenProvider {

    private static final Logger log = LoggerFactory.getLogger(JwtTokenProvider.class);

    /** HS256 要求密钥至少 256 位（32 字节） */
    private static final int MIN_KEY_BYTES = 32;

    private final Key key;
    private final long expireMillis;

    public JwtTokenProvider(
            @Value("${app.jwt.secret}") String secret,
            @Value("${app.jwt.expire-minutes:720}") long expireMinutes) {
        this.key = Keys.hmacShaKeyFor(resolveKeyBytes(secret));
        this.expireMillis = expireMinutes * 60_000L;
    }

    /**
     * 签发 token：sub = accountId，其余为便于排查的冗余声明。
     *
     * <p>唯一参与鉴权裁决的冗余声明是 {@code tv}（会话版本号）：过滤器会拿它和库里
     * {@code sys_user.token_version} 比对，对不上就当作未登录。改密 / 重置密码 / 封禁 /
     * 注销时把库里的值 +1，即可让该账号**已签发的全部 token 立即失效**（无状态 JWT 的吊销做法）。
     */
    public String createToken(Long accountId, String username, String role,
                              String adminRole, Integer tokenVersion) {
        Date now = new Date();
        return Jwts.builder()
                .setSubject(String.valueOf(accountId))
                // 同一秒内连续登录（或多设备并发登录）时，秒级 iat/exp 会让 token 完全相同，
                // 会话台账按 token 哈希去重就只会留一条 —— 单会话吊销会误伤。
                // jti 保证每次签发的 token 唯一。
                .claim("jti", UUID.randomUUID().toString())
                .claim("username", username)
                .claim("role", role)
                .claim("adminRole", adminRole)
                .claim("tv", tokenVersion == null ? 0 : tokenVersion)
                .setIssuedAt(now)
                .setExpiration(new Date(now.getTime() + expireMillis))
                .signWith(key, SignatureAlgorithm.HS256)
                .compact();
    }

    /**
     * 解析 token。
     *
     * @return 载荷（账号 ID + 会话版本号）；签名不对 / 已过期 / 格式错误一律返回 {@code null}
     *         （调用方按「未登录」处理，不区分具体原因，避免给探测者反馈）
     */
    public TokenPayload parse(String token) {
        if (token == null || token.isBlank()) return null;
        try {
            Claims claims = Jwts.parserBuilder()
                    .setSigningKey(key)
                    .build()
                    .parseClaimsJws(token)
                    .getBody();
            Object tv = claims.get("tv");
            // 老 token 没有 tv 声明：按 0 处理，与库里默认值一致，不会造成全站掉线
            int version = tv instanceof Number n ? n.intValue() : 0;
            return new TokenPayload(Long.valueOf(claims.getSubject()), version);
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("token 解析失败：{}", e.getMessage());
            return null;
        }
    }

    /** token 载荷：只放身份标识与会话版本，权限一律请求时查库 */
    public record TokenPayload(Long accountId, int tokenVersion) {
    }

    /**
     * 密钥解析：优先按 Base64 解（配置里写的是 Base64），失败则按原始 UTF-8 处理，
     * 不足 32 字节时右补零并告警——宁可启动成功也别在生产上因配置格式差异直接起不来。
     */
    private byte[] resolveKeyBytes(String secret) {
        byte[] bytes;
        try {
            bytes = Decoders.BASE64.decode(secret);
        } catch (Exception e) {
            bytes = secret.getBytes(StandardCharsets.UTF_8);
        }
        if (bytes.length < MIN_KEY_BYTES) {
            log.warn("app.jwt.secret 不足 {} 字节，已自动补零。生产环境请通过 JWT_SECRET 注入足够的随机密钥",
                    MIN_KEY_BYTES);
            byte[] padded = new byte[MIN_KEY_BYTES];
            System.arraycopy(bytes, 0, padded, 0, bytes.length);
            return padded;
        }
        return bytes;
    }
}
