package com.asset.module.consign.controller;

import com.asset.common.api.R;
import com.asset.module.consign.dto.ConsignmentDtos;
import com.asset.module.consign.service.ConsignmentService;
import com.asset.security.AdminPermission;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 审核中心 · 委托审核（第 4 个 Tab） */
@Tag(name = "后台-委托审核", description = "申请受理 + 核验上架两段式")
@RestController
@RequestMapping("/api/admin/consignments")
public class AdminConsignmentController {

    private final ConsignmentService service;

    public AdminConsignmentController(ConsignmentService service) {
        this.service = service;
    }

    @Operation(summary = "委托列表", description = "status 可筛：APPLIED 待受理 / SUBMITTED 待核验 等")
    @GetMapping
    @RequirePermission(value = AdminPermission.CONSIGN, action = "查看委托审核", write = false)
    public R<List<ConsignmentDtos.ConsignmentVO>> list(@RequestParam(required = false) String status) {
        return R.ok(service.adminList(status));
    }

    @Operation(summary = "受理委托申请", description = "APPLIED → ACCEPTED / APPLY_REJECTED；不予受理必须填原因")
    @PostMapping("/{id}/accept")
    @RequirePermission(value = AdminPermission.CONSIGN, action = "受理委托申请")
    public R<Void> accept(@PathVariable Long id, @RequestBody ConsignmentDtos.DecisionRequest req) {
        service.accept(id, Boolean.TRUE.equals(req.approved()), req.remark());
        return R.ok();
    }

    @Operation(summary = "核验委托", description = "通过后平台生成并上架发布；驳回必填原因")
    @PutMapping("/{id}/review")
    @RequirePermission(value = AdminPermission.CONSIGN, action = "核验个人委托")
    public R<Void> review(@PathVariable Long id, @RequestBody ConsignmentDtos.DecisionRequest req) {
        service.review(id, Boolean.TRUE.equals(req.approved()), req.remark());
        return R.ok();
    }
}
