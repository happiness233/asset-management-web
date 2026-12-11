package com.asset.module.auth.dto;

import jakarta.validation.constraints.NotBlank;

/** 图形验证码即时校验请求（失焦时调用，不销毁验证码） */
public record CaptchaVerifyRequest(
        @NotBlank(message = "验证码标识不能为空") String id,
        @NotBlank(message = "请输入图形验证码") String code
) {
}
