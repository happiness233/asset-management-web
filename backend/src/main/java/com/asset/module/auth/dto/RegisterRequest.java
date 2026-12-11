package com.asset.module.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 注册请求。
 *
 * <p>字段与前端 {@code RegisterForm} 一一对应。校验只管「格式」，
 * 业务规则（用户名/手机号是否被占、邀请码是否有效、验证码是否正确）放在
 * {@code AuthService#register} 里——那里才能同时保证原子性与准确文案。
 *
 * <p>企业注册只创建账号（{@code enterprise_status = NONE}），
 * 统一社会信用代码与资质材料在「认证中心」提交，审核通过才有发布权限。
 */
public record RegisterRequest(
        /** PERSONAL / ENTERPRISE */
        @NotBlank(message = "请选择账号类型")
        String userType,

        @NotBlank(message = "请输入用户名")
        @Pattern(regexp = "^[A-Za-z][A-Za-z0-9_]{3,19}$",
                message = "用户名需 4-20 位，字母开头，可含数字与下划线")
        String username,

        @NotBlank(message = "请输入密码")
        String password,

        @NotBlank(message = "请输入手机号")
        @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
        String phone,

        @Size(max = 64, message = "昵称过长")
        String nickname,

        @Size(max = 64, message = "姓名过长")
        String realName,

        /** 企业单位名称（营业执照全称） */
        @Size(max = 128, message = "单位名称过长")
        String company,

        /** 企业注册必填：平台邀请码 */
        String inviteCode,

        /** 企业经办人职务（选填） */
        @Size(max = 64, message = "职务过长")
        String contactTitle,

        @NotBlank(message = "请先获取图形验证码")
        String captchaId,

        @NotBlank(message = "请输入图形验证码")
        String captchaCode,

        /**
         * 短信验证码（可选）。
         *
         * <p>只有在短信通道**已接入**（{@code app.sms.enabled=true} 且有 endpoint）时
         * 服务端才强制要求并校验；通道关闭时不参与校验，注册仍以图形验证码为准。
         * 这样"接上通信服务商"不需要改前端与后端业务代码，只是配置生效。
         */
        String smsCode
) {
}
