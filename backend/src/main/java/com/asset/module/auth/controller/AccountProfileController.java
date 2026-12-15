package com.asset.module.auth.controller;

import com.asset.common.api.R;
import com.asset.module.auth.dto.AccountProfileDtos;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 账号类型展示配置（匿名）。
 *
 * <p>注册页在登录前就要展示两类账号的名称与能力，所以接口匿名可达，
 * 并在 {@code AnonRateLimitFilter} 的 GUARDED 里按 IP 频控。
 *
 * <p><b>能力可扩展</b>：以后给某类账号增加功能，只需在 {@link #profiles()} 的
 * capabilities 里加一项，前端所有展示点（资料页 / 注册页 / 个人中心 / 后台）自动同步。
 */
@Tag(name = "认证-账号类型展示", description = "账号类型的专业命名与能力标签，前端统一读取")
@RestController
@RequestMapping("/api/auth")
public class AccountProfileController {

    @Operation(summary = "账号类型展示配置",
            description = "返回个人/企业两类账号的名称、徽标、定位与能力标签；不含权限逻辑")
    @GetMapping("/account-profiles")
    public R<AccountProfileDtos.Profiles> profiles() {
        return R.ok(new AccountProfileDtos.Profiles(List.of(
                new AccountProfileDtos.Profile(
                        "PERSONAL", "个人账号", "个人", "面向个人用户的资产服务入口",
                        List.of("资产委托", "意向对接", "法拍报名")),
                new AccountProfileDtos.Profile(
                        "ENTERPRISE", "企业账号", "企业", "面向机构用户的资产处置入口",
                        List.of("资产发布", "机构处置", "资质审核"))
        )));
    }
}
