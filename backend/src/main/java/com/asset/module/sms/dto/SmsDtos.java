package com.asset.module.sms.dto;

/**
 * 短信验证码的请求/响应体。
 *
 * <p>响应里**永远不带验证码明文**，也不回显验证码（真实通道下发了什么只有用户手机知道）。
 */
public final class SmsDtos {

    private SmsDtos() {
    }

    /**
     * 通道状态。
     *
     * <p>前端据此决定"输入框可用"还是"锁住并显示原因"。
     * 未配置时 {@code reason} 一定有值；配置后为 null。
     *
     * @param configured     是否可发送
     * @param provider       通道名（排障用，展示可不显示）
     * @param reason         不可用原因（人话，直接展示）
     * @param codeMinutes    验证码有效期
     * @param resendSeconds  再次发送的冷却秒数
     */
    public record ChannelVO(boolean configured, String provider, String reason,
                            int codeMinutes, int resendSeconds) {
    }

    /** 发送验证码：phone + scene */
    public record SendRequest(String phone, String scene) {
    }

    /** 发送结果：不返回验证码，只告诉前端多久有效、多久能再发 */
    public record SendResult(boolean success, int expireSeconds, int resendSeconds, String message) {
    }

    /** 校验（不消费）：供表单失焦/提交前本地确认 */
    public record VerifyRequest(String phone, String scene, String code) {
    }

    public record VerifyResult(boolean valid, String message) {
    }
}
