package com.asset.module.sms.service;

import com.asset.common.exception.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 通用 HTTP 短信网关适配器。
 *
 * <p>绝大多数短信服务商（阿里云、腾讯云、容联、云片……）都提供"HTTP + JSON + 令牌"
 * 的发送接口，差异只在字段名。所以这里做一个最小可用的通用适配器：只要对方能接受
 * <pre>
 * POST {endpoint}
 * Authorization: Bearer {token}
 * {"phone":"138...","code":"123456","scene":"REGISTER","sign":"资产处置平台","expireMinutes":5}
 * </pre>
 * 就能直接接上；字段名不同的，改这一个类即可，业务侧无感。
 *
 * <p><b>默认关闭</b>：{@code app.sms.enabled=false} 或未配 endpoint 时
 * {@link #configured()} 为 false，前端会把短信入口锁定并展示 {@link #disabledReason()}。
 * 接上通信接口只需改配置：
 * <pre>
 * app:
 *   sms:
 *     enabled: true
 *     endpoint: https://sms.example.com/api/send
 *     token: ${SMS_TOKEN}
 * </pre>
 */
@Component
public class HttpSmsSender implements SmsSender {

    private static final Logger log = LoggerFactory.getLogger(HttpSmsSender.class);

    private static final String FALLBACK_REASON = "短信通道尚未接入通信服务商，验证码暂无法下发";

    private final boolean enabled;
    private final String provider;
    private final String endpoint;
    private final String token;
    private final String sign;
    private final int timeoutMs;
    private final String disabledReason;
    private final ObjectMapper objectMapper;
    private final HttpClient http;

    public HttpSmsSender(@Value("${app.sms.enabled:false}") boolean enabled,
                         @Value("${app.sms.provider:generic-http}") String provider,
                         @Value("${app.sms.endpoint:}") String endpoint,
                         @Value("${app.sms.token:}") String token,
                         @Value("${app.sms.sign:资产处置平台}") String sign,
                         @Value("${app.sms.timeout-ms:5000}") int timeoutMs,
                         @Value("${app.sms.disabled-reason:}") String disabledReason,
                         ObjectMapper objectMapper) {
        this.enabled = enabled;
        this.provider = provider == null || provider.isBlank() ? "generic-http" : provider.trim();
        this.endpoint = endpoint == null ? "" : endpoint.trim();
        this.token = token == null ? "" : token.trim();
        this.sign = sign;
        this.timeoutMs = timeoutMs <= 0 ? 5000 : timeoutMs;
        this.disabledReason = disabledReason == null || disabledReason.isBlank()
                ? FALLBACK_REASON : disabledReason.trim();
        this.objectMapper = objectMapper;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(this.timeoutMs))
                .build();
        if (configured()) {
            log.info("短信通道已启用：provider={}，endpoint={}", this.provider, this.endpoint);
        } else {
            log.info("短信通道未启用（app.sms.enabled={}，endpoint {}），短信入口将对用户锁定",
                    enabled, this.endpoint.isEmpty() ? "未配置" : "已配置");
        }
    }

    @Override
    public String provider() {
        return provider;
    }

    @Override
    public boolean configured() {
        return enabled && !endpoint.isEmpty();
    }

    @Override
    public String disabledReason() {
        return disabledReason;
    }

    @Override
    public void send(String phone, String code, String scene, int minutes) {
        if (!configured()) {
            throw BusinessException.badRequest(disabledReason);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("phone", phone);
        body.put("code", code);
        body.put("scene", scene);
        body.put("sign", sign);
        body.put("expireMinutes", minutes);

        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofMillis(timeoutMs))
                .header("Content-Type", "application/json;charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(writeJson(body), StandardCharsets.UTF_8));
        if (!token.isEmpty()) {
            builder.header("Authorization", "Bearer " + token);
        }

        try {
            HttpResponse<String> response = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() / 100 != 2) {
                // 不把服务商原文直接抛给用户：里面可能带内部错误码与链路信息
                log.error("短信发送失败：provider={}，HTTP {}，响应 {}", provider,
                        response.statusCode(), abbreviate(response.body()));
                throw BusinessException.badRequest("短信发送失败（通道返回 " + response.statusCode() + "），请稍后重试");
            }
            log.info("短信已提交通道：provider={}，scene={}，手机号 {}", provider, scene, mask(phone));
        } catch (BusinessException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw BusinessException.badRequest("短信发送被中断，请稍后重试");
        } catch (Exception e) {
            log.error("短信通道调用异常：provider={}，{}", provider, e.toString());
            throw BusinessException.badRequest("短信通道暂时不可用，请稍后重试");
        }
    }

    private String writeJson(Map<String, Object> body) {
        try {
            return objectMapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new IllegalStateException("短信请求体序列化失败", e);
        }
    }

    private static String abbreviate(String text) {
        if (text == null) return "";
        return text.length() > 300 ? text.substring(0, 300) + "..." : text;
    }

    private static String mask(String phone) {
        if (phone == null || phone.length() != 11) return phone;
        return phone.substring(0, 3) + "****" + phone.substring(7);
    }
}
