package com.asset.module.lead.controller;

import com.asset.common.api.R;
import com.asset.common.exception.BusinessException;
import com.asset.module.lead.dto.LeadVO;
import com.asset.module.lead.dto.SubmitLeadRequest;
import com.asset.module.lead.service.LeadService;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 前台意向接口。
 *
 * <p>必须登录：{@code /api/portal/**} 只有 GET 是公开的，写操作走 {@code anyRequest().authenticated()}。
 * 归属账号一律从 {@link AuthContext} 取，请求体里没有 userId。
 */
@Tag(name = "前台-意向", description = "提交意向、我的意向")
@RestController
@RequestMapping("/api/portal")
public class PortalLeadController {

    private final LeadService leadService;

    public PortalLeadController(LeadService leadService) {
        this.leadService = leadService;
    }

    @Operation(summary = "提交意向", description = "需登录；同一账号同一标的 24 小时内只能提交一次")
    @PostMapping("/leads")
    public R<LeadVO> submit(@Valid @RequestBody SubmitLeadRequest request) {
        return R.ok(leadService.submit(currentUserId(), request));
    }

    @Operation(summary = "我的意向")
    @GetMapping("/my/leads")
    public R<List<LeadVO>> myLeads() {
        return R.ok(leadService.myLeads(currentUserId()));
    }

    @Operation(summary = "我对某个标的的意向", description = "详情页据此把按钮改成「已提交」")
    @GetMapping("/my/leads/{listingId}")
    public R<LeadVO> myLeadOfListing(@PathVariable Long listingId) {
        return R.ok(leadService.myLeadOfListing(currentUserId(), listingId));
    }

    @Operation(summary = "取消我的意向", description = "仅进行中的线索可取消，归属按 token 校验")
    @PostMapping("/my/leads/{id}/cancel")
    public R<Void> cancelMine(@PathVariable Long id) {
        leadService.cancelMine(currentUserId(), id);
        return R.ok();
    }

    @Operation(summary = "删除我的意向", description = "逻辑删除；已成交的线索不可删除")
    @org.springframework.web.bind.annotation.DeleteMapping("/my/leads/{id}")
    public R<Void> deleteMine(@PathVariable Long id) {
        leadService.deleteMine(currentUserId(), id);
        return R.ok();
    }

    private Long currentUserId() {
        AdminPrincipal principal = AuthContext.get();
        if (principal == null) {
            throw BusinessException.unauthorized("请先登录后再提交意向");
        }
        return principal.accountId();
    }
}
