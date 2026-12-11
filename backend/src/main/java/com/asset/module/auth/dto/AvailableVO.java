package com.asset.module.auth.dto;

/**
 * 可用性检查结果（用户名 / 手机号）。
 *
 * <p>{@code available = false} 时 {@code message} 是给用户看的原因；
 * 为 {@code true} 时前端不使用 {@code message}。
 *
 * <p>注意：这是**公开接口**，会被用来枚举账号。因此文案统一为
 * 「该用户名已被占用」，不透露账号的角色、状态、注册时间等信息。
 */
public record AvailableVO(boolean available, String message) {

    public static AvailableVO of(boolean available, String message) {
        return new AvailableVO(available, message);
    }
}
