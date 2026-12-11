package com.asset.module.usercenter.controller;

import com.asset.common.api.R;
import com.asset.module.usercenter.dto.MyDtos;
import com.asset.module.usercenter.service.MyAccountService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 被封禁账号的自助申诉入口（匿名）。
 *
 * <p>封禁账号登录会返回 403，不可能拿到 token，所以只能放在 {@code /api/auth/**}
 * 的匿名白名单里，并用本人用户名 + 密码证明身份。写入的仍是
 * {@code sys_user.unban_status = PENDING}，复核权在后台超管。
 */
@Tag(name = "前台-账号申诉", description = "被封禁账号凭本人凭据提交解封申请")
@RestController
@RequestMapping("/api/auth")
public class PortalUnbanController {

    private final MyAccountService accountService;

    public PortalUnbanController(MyAccountService accountService) {
        this.accountService = accountService;
    }

    @Operation(summary = "申请解封", description = "匿名；需本人用户名与密码，仅封禁中的个人/企业账号可提交")
    @PostMapping("/unban-request")
    public R<Void> request(@RequestBody MyDtos.UnbanRequest req) {
        accountService.unbanRequest(req);
        return R.ok();
    }
}
