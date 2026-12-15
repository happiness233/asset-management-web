package com.asset.module.auth.dto;

import java.util.List;

/**
 * 账号类型展示配置。
 *
 * <p><b>为什么单独下发而不是写死在前端</b>：账号的"身份"是稳定的（个人 / 企业），
 * 但"能做什么"会随着平台功能增减变化。把命名与能力标签放在后端一处定义、
 * 前端统一读取，以后加功能只改这里，不用满项目找文案。
 *
 * <p>注意：这里只是<b>展示层</b>，不改变 role / user_type 的内部码——
 * 权限判断、JWT、数据库都沿用 USER / ENTERPRISE / PERSONAL。
 */
public final class AccountProfileDtos {

    /** 一种账号类型的展示信息 */
    public record Profile(
            /** 内部码：PERSONAL / ENTERPRISE，前端据此匹配当前用户 */
            String code,
            /** 专业名称：个人账号 / 企业账号 */
            String name,
            /** 简短徽标：个人 / 企业 */
            String badge,
            /** 一句话定位 */
            String tagline,
            /** 能力标签：如 资产委托、意向对接 */
            List<String> capabilities
    ) {
    }

    /** 全部账号类型配置 */
    public record Profiles(List<Profile> profiles) {
    }

    private AccountProfileDtos() {
    }
}
