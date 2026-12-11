package com.asset.module.consign.controller;

import com.asset.common.api.R;
import com.asset.common.exception.BusinessException;
import com.asset.module.consign.dto.ConsignmentDtos;
import com.asset.module.consign.service.ConsignmentService;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 我的委托（个人用户自助入口） */
@Tag(name = "前台-我的委托", description = "申请、补材料、撤回、删除")
@RestController
@RequestMapping("/api/portal/my/consignments")
public class PortalConsignmentController {

    private final ConsignmentService service;

    public PortalConsignmentController(ConsignmentService service) {
        this.service = service;
    }

    @Operation(summary = "我的委托", description = "返回前先惰性清理撤回满 3 天未再提交的单据")
    @GetMapping
    public R<List<ConsignmentDtos.ConsignmentVO>> mine() {
        return R.ok(service.mine(currentUserId()));
    }

    @Operation(summary = "提交委托申请", description = "申请阶段不要求权属材料")
    @PostMapping
    public R<ConsignmentDtos.ConsignmentVO> submit(@RequestBody ConsignmentDtos.ConsignmentForm form) {
        return R.ok(service.submit(currentUserId(), form));
    }

    @Operation(summary = "编辑 / 补材料 / 重新申请", description = "action=SAVE 仅保存（不取消撤回计时）")
    @PutMapping("/{id}")
    public R<ConsignmentDtos.ConsignmentVO> update(@PathVariable Long id,
                                                    @RequestBody ConsignmentDtos.UpdateRequest req) {
        return R.ok(service.update(currentUserId(), id, req));
    }

    @Operation(summary = "撤回委托", description = "已上架的同时关闭挂牌；撤回后 3 天未再提交自动删除")
    @PostMapping("/{id}/withdraw")
    public R<Void> withdraw(@PathVariable Long id) {
        service.withdraw(currentUserId(), id);
        return R.ok();
    }

    @Operation(summary = "删除委托", description = "审核中或已上架的须先撤回")
    @DeleteMapping("/{id}")
    public R<Void> delete(@PathVariable Long id) {
        service.delete(currentUserId(), id);
        return R.ok();
    }

    private Long currentUserId() {
        AdminPrincipal p = AuthContext.get();
        if (p == null) throw BusinessException.unauthorized("请先登录");
        return p.accountId();
    }
}
