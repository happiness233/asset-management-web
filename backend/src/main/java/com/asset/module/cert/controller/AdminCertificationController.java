package com.asset.module.cert.controller;

import com.asset.common.api.PageData;
import com.asset.common.api.R;
import com.asset.module.cert.dto.CertDtos;
import com.asset.module.cert.service.CertificationService;
import com.asset.security.AdminPermission;
import com.asset.security.AuthContext;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 认证审核（后台）。
 *
 * <p>审核对象是**账号**（`userId`），不是实名记录 ID——运营关心的是"这个人能不能通过"。
 */
@Tag(name = "后台-认证审核", description = "实名审核、待审队列与计数、用户详情")
@RestController
@RequestMapping("/api/admin")
public class AdminCertificationController {

    private final CertificationService service;

    public AdminCertificationController(CertificationService service) {
        this.service = service;
    }

    @Operation(summary = "待审队列", description = "type = identity | enterprise | asset | consignment；四类都取真实数据，口径与计数一致")
    @GetMapping("/reviews/queue")
    @RequirePermission(value = AdminPermission.REVIEW, action = "查看审核队列", write = false)
    public R<List<CertDtos.ReviewQueueRow>> queue(@RequestParam(required = false) String type) {
        return R.ok(service.reviewQueue(type));
    }

    @Operation(summary = "企业资质申请记录（分页，含已通过 / 已驳回）",
            description = "列表脱敏且不下发材料地址；按 scopeRegions 收敛；返回 {list,total,page,size}")
    @GetMapping("/enterprises/applications")
    @RequirePermission(value = AdminPermission.REVIEW, action = "查看企业资质申请记录", write = false)
    public R<PageData<CertDtos.EnterpriseApplicationVO>> enterpriseApplications(
            @RequestParam(required = false, defaultValue = "1") Integer page,
            @RequestParam(required = false, defaultValue = "10") Integer size) {
        return R.ok(service.enterpriseApplications(page == null ? 1 : page, size == null ? 10 : size));
    }

    @Operation(summary = "待审计数（四类）")
    @GetMapping("/reviews/counts")
    @RequirePermission(value = AdminPermission.REVIEW, action = "查看审核计数", write = false)
    public R<CertDtos.ReviewCountsVO> counts() {
        return R.ok(service.reviewCounts());
    }

    @Operation(summary = "用户详情（审核抽屉）", description = "含证件照地址；身份证号仍只返回脱敏值")
    @GetMapping("/identities/{userId}")
    @RequirePermission(value = AdminPermission.REVIEW, action = "查看实名材料", write = false)
    public R<CertDtos.AdminUserDetailVO> detail(@PathVariable Long userId) {
        return R.ok(service.adminDetail(userId));
    }

    @Operation(summary = "查看完整敏感信息",
            description = "手机号 / 身份证号；每次查看写一条审计日志。列表与详情只给脱敏值")
    @GetMapping("/identities/{userId}/sensitive")
    @RequirePermission(value = AdminPermission.REVIEW,
            anyOf = {AdminPermission.USER, AdminPermission.ENTERPRISE},
            action = "查看完整敏感信息", write = false)
    public R<String> sensitive(@PathVariable Long userId,
                               @RequestParam String field) {
        return R.ok(service.revealSensitive(userId, field));
    }

    @Operation(summary = "审核实名", description = "通过 → APPROVED；驳回必填原因并释放身份证占用")
    @PutMapping("/identities/{userId}/review")
    @RequirePermission(value = AdminPermission.REVIEW, action = "审核实名认证")
    public R<Void> review(@PathVariable Long userId,
                          @RequestBody CertDtos.IdentityReviewRequest request) {
        service.reviewIdentity(userId,
                Boolean.TRUE.equals(request.approved()),
                request.rejectReason(),
                request.remark());
        return R.ok();
    }

    @Operation(summary = "审核企业资质", description = "通过后该企业才具备发布权限；驳回必填原因并退回可重提")
    @PutMapping("/enterprises/{userId}/review")
    @RequirePermission(value = AdminPermission.REVIEW, action = "审核企业资质")
    public R<Void> reviewEnterprise(@PathVariable Long userId,
                                    @RequestBody CertDtos.IdentityReviewRequest request) {
        service.reviewEnterprise(userId,
                Boolean.TRUE.equals(request.approved()),
                request.rejectReason(),
                request.remark());
        return R.ok();
    }
}
