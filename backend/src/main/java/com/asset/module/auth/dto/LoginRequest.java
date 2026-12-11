package com.asset.module.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 登录请求。
 *
 * <p>只收账号与密码：**账号角色、权限一律由服务端按 token 判定**，
 * 请求体里带 role / adminRole 的字段即使传了也不会被读取（越权的常见入口）。
 */
@Data
public class LoginRequest {

    @NotBlank(message = "请输入用户名")
    @Size(max = 64, message = "用户名过长")
    private String username;

    @NotBlank(message = "请输入密码")
    @Size(max = 128, message = "密码过长")
    private String password;
}
