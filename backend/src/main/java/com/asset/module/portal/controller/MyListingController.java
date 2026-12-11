package com.asset.module.portal.controller;

import com.asset.common.api.R;
import com.asset.common.exception.BusinessException;
import com.asset.module.portal.dto.AdminListingVO;
import com.asset.module.portal.dto.ListingSaveRequest;
import com.asset.module.portal.service.MyListingService;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 我的发布（企业 / 委托主体的自助入口）。
 *
 * <p>与 {@code /api/admin/listings} 是两套入口，不是同一套接口的不同权限：
 * 后台是"平台替谁发、替谁审"，这里是"我自己发、自己撤、自己上下架"。
 * 归属一律取自 token，接口不接受任何"替别人操作"的参数。
 */
@Tag(name = "前台-我的发布", description = "企业/委托主体自助发布、提交审核、撤回与上下架")
@RestController
@RequestMapping("/api/portal/my/listings")
public class MyListingController {

    private final MyListingService service;

    public MyListingController(MyListingService service) {
        this.service = service;
    }

    @Operation(summary = "我发布的资产", description = "含审核状态、驳回原因、下架原因；回收站条目不返回")
    @GetMapping
    public R<List<AdminListingVO>> mine() {
        return R.ok(service.mine(currentUserId()));
    }

    @Operation(summary = "发布 / 编辑", description = "需企业资质通过；新建为草稿，编辑后审核结论归零")
    @PostMapping
    public R<AdminListingVO> save(@RequestBody ListingSaveRequest request) {
        return R.ok(service.save(currentUserId(), request));
    }

    @Operation(summary = "编辑我发布的资产", description = "id 以路径为准；编辑后审核结论归零")
    @PutMapping("/{id}")
    public R<AdminListingVO> update(@PathVariable Long id, @RequestBody ListingSaveRequest request) {
        return R.ok(service.save(currentUserId(), id, request));
    }

    @Operation(summary = "提交审核", description = "草稿 / 已驳回 / 已下架 → 待审核")
    @PostMapping("/{id}/submit-review")
    public R<Void> submitReview(@PathVariable Long id) {
        service.submitReview(currentUserId(), id);
        return R.ok();
    }

    @Operation(summary = "撤回审核", description = "待审核 → 草稿，撤回后才能改内容")
    @PostMapping("/{id}/withdraw")
    public R<Void> withdraw(@PathVariable Long id) {
        service.withdrawReview(currentUserId(), id);
        return R.ok();
    }

    @Operation(summary = "自助上下架", description = "上架需审核已通过；下架必须填原因")
    @PutMapping("/{id}/status")
    public R<Void> changeStatus(@PathVariable Long id, @RequestBody Map<String, String> body) {
        service.changeStatus(currentUserId(), id, body.get("status"), body.get("reason"));
        return R.ok();
    }

    private Long currentUserId() {
        AdminPrincipal principal = AuthContext.get();
        if (principal == null) {
            throw BusinessException.unauthorized("请先登录");
        }
        return principal.accountId();
    }
}
