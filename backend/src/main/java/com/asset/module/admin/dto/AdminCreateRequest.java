package com.asset.module.admin.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 新增管理员请求。
 *
 * <p>{@code adminRole} 不在这里做白名单校验——"谁有资格创建哪一级"取决于
 * **当前登录者的层级**（来自 token），只能由服务端结合会话判断，不能靠请求参数。
 */
public record AdminCreateRequest(
        @NotBlank(message = "请输入用户名")
        @Pattern(regexp = "^[A-Za-z][A-Za-z0-9_]{3,19}$",
                message = "用户名需字母开头，4-20 位字母/数字/下划线")
        String username,

        @NotBlank(message = "请填写显示名称")
        @Size(max = 64, message = "显示名称过长")
        String nickname,

        @Size(max = 20, message = "手机号过长")
        String phone,

        @NotBlank(message = "请设置初始密码")
        String password,

        /** SUPER / ADMIN（SYSTEM 唯一且不可新增） */
        @NotBlank(message = "请选择管理员层级")
        String adminRole,

        /** 模块权限（仅运营管理员生效；留空用默认值） */
        List<String> permissions,

        /** 临时授权到期日（yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss，留空=长期） */
        String permissionExpireAt,

        Boolean readOnly,

        /** 数据范围：负责区域枚举；空 = 全部 */
        List<String> scopeRegions
) {
}
