package com.asset.module.auction.controller;

import com.asset.common.api.R;
import com.asset.module.auction.dto.AuctionDtos;
import com.asset.module.auction.service.AuctionService;
import com.asset.security.AdminPermission;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 后台法拍：场次管理、报名资格初核、依裁定录入结果 */
@Tag(name = "后台-法拍管理", description = "场次、报名初核、结果录入")
@RestController
@RequestMapping("/api/admin")
public class AdminAuctionController {

    private final AuctionService service;

    public AdminAuctionController(AuctionService service) {
        this.service = service;
    }

    @Operation(summary = "场次列表")
    @GetMapping("/auction-sessions")
    @RequirePermission(value = AdminPermission.AUCTION, action = "查看法拍场次", write = false)
    public R<List<AuctionDtos.SessionVO>> sessions(
            @RequestParam(defaultValue = "false") boolean includeDeleted) {
        return R.ok(service.sessions(includeDeleted));
    }

    @Operation(summary = "场次详情")
    @GetMapping("/auction-sessions/{id}")
    @RequirePermission(value = AdminPermission.AUCTION, action = "查看法拍场次", write = false)
    public R<AuctionDtos.SessionVO> session(@PathVariable Long id) {
        return R.ok(service.session(id));
    }

    @Operation(summary = "报名列表（按场次）")
    @GetMapping("/auction-signups")
    @RequirePermission(value = AdminPermission.AUCTION, action = "查看法拍报名", write = false)
    public R<List<AuctionDtos.SignupVO>> signups(@RequestParam(required = false) Long sessionId) {
        return R.ok(service.adminSignups(sessionId));
    }

    @Operation(summary = "资格初核")
    @PutMapping("/auction-signups/{id}/review")
    @RequirePermission(value = AdminPermission.AUCTION, action = "审核法拍报名")
    public R<Void> reviewSignup(@PathVariable Long id, @RequestBody AuctionDtos.DecisionRequest req) {
        service.reviewSignup(id, Boolean.TRUE.equals(req.approved()), req.remark());
        return R.ok();
    }

    @Operation(summary = "依法院裁定录入结果", description = "只写 auction_result，不改 listing 为 DEALT")
    @PostMapping("/auction-sessions/{id}/result")
    @RequirePermission(value = AdminPermission.AUCTION, action = "录入法拍结果")
    public R<Void> recordResult(@PathVariable Long id, @RequestBody AuctionDtos.ResultRequest req) {
        service.recordResult(id, req);
        return R.ok();
    }

    @Operation(summary = "流拍后重新开拍")
    @PostMapping("/auction-sessions/{id}/reopen")
    @RequirePermission(value = AdminPermission.AUCTION, action = "重新开拍")
    public R<AuctionDtos.SessionVO> reopen(@PathVariable Long id) {
        return R.ok(service.reopen(id));
    }

    @Operation(summary = "删除场次", description = "仅法院裁定撤回的场次可作废")
    @DeleteMapping("/auction-sessions/{id}")
    @RequirePermission(value = AdminPermission.AUCTION, action = "删除法拍场次")
    public R<Void> delete(@PathVariable Long id, @RequestParam(required = false) String reason) {
        service.deleteSession(id, reason);
        return R.ok();
    }
}
