package com.asset.module.auth.controller;

import com.asset.common.api.R;
import com.asset.module.auth.dto.AccountProfileDtos;
import com.asset.module.system.service.AccountCapabilityService;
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
 * <p><b>能力标签后台可配置</b>：名称/徽标/定位稳定，能力标签从
 * {@code sys_account_capability} 读取，运营在后台改完立即生效（写后清缓存）。
 */
@Tag(name = "认证-账号类型展示", description = "账号类型的专业命名与能力标签，前端统一读取")
@RestController
@RequestMapping("/api/auth")
public class AccountProfileController {

    private final AccountCapabilityService capabilities;

    public AccountProfileController(AccountCapabilityService capabilities) {
        this.capabilities = capabilities;
    }

    @Operation(summary = "账号类型展示配置",
            description = "返回个人/企业两类账号的名称、徽标、定位与能力标签；能力标签后台可配置")
    @GetMapping("/account-profiles")
    public R<AccountProfileDtos.Profiles> profiles() {
        return R.ok(new AccountProfileDtos.Profiles(List.of(
                new AccountProfileDtos.Profile(
                        "PERSONAL", "个人账号", "个人", "面向个人用户的资产服务入口",
                        capabilities.capabilitiesOf("PERSONAL")),
                new AccountProfileDtos.Profile(
                        "ENTERPRISE", "企业账号", "企业", "面向机构用户的资产处置入口",
                        capabilities.capabilitiesOf("ENTERPRISE"))
        )));
    }
}
