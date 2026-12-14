package com.asset.module.auction.controller;

import com.asset.common.api.R;
import com.asset.common.exception.BusinessException;
import com.asset.module.auction.dto.AuctionDtos;
import com.asset.module.auction.service.AuctionService;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 前台法拍：公告展示、报名登记（辅助机构口径，不组织竞价） */
@Tag(name = "前台-法拍", description = "场次公告与报名登记")
@RestController
@RequestMapping("/api/portal")
public class PortalAuctionController {

    private final AuctionService service;

    public PortalAuctionController(AuctionService service) {
        this.service = service;
    }

    @Operation(summary = "法拍场次列表", description = "状态按报名/开拍时间窗实时推导")
    @GetMapping("/auction-sessions")
    public R<List<AuctionDtos.SessionVO>> sessions() {
        return R.ok(service.sessions(false));
    }

    @Operation(summary = "场次详情")
    @GetMapping("/auction-sessions/{id}")
    public R<AuctionDtos.SessionVO> session(@PathVariable Long id) {
        return R.ok(service.session(id));
    }

    @Operation(summary = "按发布 ID 查场次")
    @GetMapping("/auction-sessions/by-listing/{listingId}")
    public R<AuctionDtos.SessionVO> byListing(@PathVariable Long listingId) {
        return R.ok(service.sessionByListing(listingId));
    }

    @Operation(summary = "我的报名（需登录）")
    @GetMapping("/my/auction-signups")
    public R<List<AuctionDtos.SignupVO>> mySignups() {
        return R.ok(service.mySignups(currentUserId()));
    }

    @Operation(summary = "报名参拍", description = "仅资格登记；不写线索、不锁定资产、不产生成交")
    @PostMapping("/auction-signups")
    public R<AuctionDtos.SignupVO> signup(@RequestBody AuctionDtos.SignupForm form) {
        return R.ok(service.submit(currentUserId(), form));
    }

    @Operation(summary = "取消报名", description = "仅本人、初核阶段、报名截止前可取消；取消后可重新报名")
    @DeleteMapping("/auction-signups/{id}")
    public R<Void> cancelSignup(@PathVariable Long id) {
        service.cancelSignup(currentUserId(), id);
        return R.ok();
    }

    // 开拍提醒订阅列表由 /portal/my/auction-reminders 提供；此处只处理报名。

    private Long currentUserId() {
        AdminPrincipal p = AuthContext.get();
        if (p == null) throw BusinessException.unauthorized("请先登录");
        return p.accountId();
    }
}
