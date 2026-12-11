package com.asset.module.lead.controller;

import com.asset.common.api.PageData;
import com.asset.common.api.R;
import com.asset.module.lead.dto.LeadActions;
import com.asset.module.lead.dto.LeadGroupQuery;
import com.asset.module.lead.dto.LeadGroupVO;
import com.asset.module.lead.dto.LeadQuery;
import com.asset.module.lead.dto.LeadVO;
import com.asset.module.lead.service.LeadService;
import com.asset.security.AdminPermission;
import com.asset.security.AuthContext;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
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
import java.util.Map;

/**
 * 后台线索管理接口。
 *
 * <p>权限：{@link AdminPermission#LEAD}。注意「职责分离」——
 * 系统管理员只做账号治理与审计，**标记成交这类业务写操作会被拦截器拒绝**，
 * 必须由超级管理员（或获授权模块的运营管理员）执行。
 */
@Tag(name = "后台-线索管理", description = "标的聚合视图、线索列表、跟进、状态流转、成交")
@RestController
@RequestMapping("/api/admin")
public class AdminLeadController {

    private final LeadService leadService;

    public AdminLeadController(LeadService leadService) {
        this.leadService = leadService;
    }

    @Operation(summary = "标的线索聚合（线索管理主视图，分页单位是标的）")
    @GetMapping("/lead-groups")
    @RequirePermission(value = AdminPermission.LEAD, action = "查看线索", write = false)
    public R<PageData<LeadGroupVO>> groups(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String leadType,
            @RequestParam(required = false) String publishType,
            @RequestParam(required = false) Boolean onlyPending,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return R.ok(leadService.groups(new LeadGroupQuery(
                keyword, status, leadType, publishType, onlyPending, sort, page, size)));
    }

    @Operation(summary = "线索统计（顶部数字条）")
    @GetMapping("/lead-stats")
    @RequirePermission(value = AdminPermission.LEAD, action = "查看线索统计", write = false)
    public R<Map<String, Object>> stats() {
        return R.ok(leadService.stats());
    }

    @Operation(summary = "线索列表", description = "带 listingId 时返回该标的全部线索；不带则筛选分页。手机号脱敏")
    @GetMapping("/leads")
    @RequirePermission(value = AdminPermission.LEAD, action = "查看线索", write = false)
    public R<PageData<LeadVO>> leads(
            @RequestParam(required = false) Long listingId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String leadType,
            @RequestParam(required = false) String publishType,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return R.ok(leadService.adminLeads(new LeadQuery(
                listingId, keyword, status, leadType, publishType, sort, page, size)));
    }

    @Operation(summary = "单个标的的线索聚合（明细页头部）")
    @GetMapping("/lead-groups/{listingId}")
    @RequirePermission(value = AdminPermission.LEAD, action = "查看线索", write = false)
    public R<LeadGroupVO> group(@PathVariable Long listingId) {
        return R.ok(leadService.groupOf(listingId));
    }

    @Operation(summary = "线索详情", description = "单条查看返回完整手机号，便于电话跟进")
    @GetMapping("/leads/{id}")
    @RequirePermission(value = AdminPermission.LEAD, action = "查看线索", write = false)
    public R<LeadVO> detail(@PathVariable Long id) {
        return R.ok(leadService.detail(id));
    }

    @Operation(summary = "变更线索状态", description = "只允许 跟进中 / 有效 / 无效；成交请走成交接口")
    @PutMapping("/leads/{id}/status")
    @RequirePermission(value = AdminPermission.LEAD, action = "变更线索状态")
    public R<Void> updateStatus(@PathVariable Long id,
                                @Valid @RequestBody LeadActions.StatusRequest request) {
        leadService.updateStatus(id, request.status());
        return R.ok();
    }

    @Operation(summary = "追加跟进记录")
    @PostMapping("/leads/{id}/follow")
    @RequirePermission(value = AdminPermission.LEAD, action = "跟进线索")
    public R<Void> addFollow(@PathVariable Long id,
                             @Valid @RequestBody LeadActions.FollowRequest request) {
        leadService.addFollow(id, request, AuthContext.get());
        return R.ok();
    }

    @Operation(summary = "标记成交", description = "同时把发布置 DEALT 并关闭同标的其他进行中线索")
    @PutMapping("/leads/{id}/deal")
    @RequirePermission(value = AdminPermission.LEAD, action = "标记线索成交")
    public R<Void> deal(@PathVariable Long id, @RequestBody(required = false) LeadActions.DealRequest request) {
        leadService.deal(id, request == null ? null : request.remark(), AuthContext.get());
        return R.ok();
    }

    @Operation(summary = "删除线索（逻辑删除）")
    @DeleteMapping("/leads/{id}")
    @RequirePermission(value = AdminPermission.LEAD, action = "删除线索")
    public R<Void> delete(@PathVariable Long id) {
        leadService.delete(id);
        return R.ok();
    }

    @Operation(summary = "批量删除线索")
    @PostMapping("/leads/batch-delete")
    @RequirePermission(value = AdminPermission.LEAD, action = "批量删除线索")
    public R<Void> batchDelete(@RequestBody LeadActions.IdsRequest request) {
        leadService.batchDelete(request.ids());
        return R.ok();
    }

    @Operation(summary = "批量分配跟进人", description = "跟进人须为启用中的管理员；NEW 自动转 FOLLOWING；单次上限 200 条")
    @PostMapping("/leads/batch-assign")
    @RequirePermission(value = AdminPermission.LEAD, action = "分配线索")
    public R<Map<String, Object>> batchAssign(@RequestBody LeadActions.AssignRequest request) {
        int count = leadService.batchAssign(request.ids(), request.handlerId(), AuthContext.get());
        return R.ok(Map.of("count", count));
    }
}
