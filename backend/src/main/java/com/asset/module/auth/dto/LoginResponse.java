package com.asset.module.auth.dto;

/**
 * 登录成功返回：token + 账号视图。
 *
 * <p>与前端 {@code LoginResult} 一一对应，前端 {@code userStore.setLoginState}
 * 直接消费，不需要再做字段映射。
 */
public record LoginResponse(String token, UserVO user) {
}
