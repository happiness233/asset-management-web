package com.asset.module.auth.dto;

/**
 * 图形验证码下发体。
 *
 * <p>{@code image} 是 data URL（{@code data:image/png;base64,...}），前端直接塞进
 * {@code <img src>}，**不含任何答案信息**，字符只存服务端。
 */
public record CaptchaVO(String id, String image, int expireSeconds) {
}
