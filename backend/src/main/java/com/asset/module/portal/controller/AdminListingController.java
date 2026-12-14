package com.asset.module.portal.controller;

import com.asset.common.api.PageData;
import com.asset.common.api.R;
import com.asset.module.portal.dto.AdminListingVO;
import com.asset.module.portal.dto.ListingSaveRequest;
import com.asset.module.portal.service.AdminListingService;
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

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 后台资产与发布接口。
 *
 * <p>权限分两个模块：
 * <ul>
 *   <li>{@link AdminPermission#ASSET}：发布、编辑、上下架、回收站；</li>
 *   <li>{@link AdminPermission#REVIEW}：审核通过 / 驳回。</li>
 * </ul>
 * 审核与发布分开授权是刻意的：谁都能发布、只有指定的人能拍板通过，
 * 否则"自己发自己审"就等于没有审核。
 */
@Tag(name = "后台-资产与发布", description = "发布、编辑、上下架、审核、回收站")
@RestController
@RequestMapping("/api/admin/listings")
public class AdminListingController {

    private final AdminListingService service;

    public AdminListingController(AdminListingService service) {
        this.service = service;
    }

    @Operation(summary = "发布列表", description = "includeDeleted=true 时返回回收站")
    @GetMapping
    @RequirePermission(value = AdminPermission.ASSET, action = "查看资产列表", write = false)
    public R<PageData<AdminListingVO>> list(
            @RequestParam(required = false) String publishType,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String reviewStatus,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String cityCode,
            @RequestParam(required = false) String districtCode,
            @RequestParam(required = false, defaultValue = "false") boolean includeDeleted,
            @RequestParam(required = false, defaultValue = "false") boolean excludeForeclosure,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return R.ok(service.list(publishType, category, status, reviewStatus, keyword,
                cityCode, districtCode, includeDeleted, excludeForeclosure, page, size));
    }

    @Operation(summary = "后台发布详情", description = "含审核备注 / 下架原因 / 发布主体 / 权属材料")
    @GetMapping("/{id}")
    @RequirePermission(value = AdminPermission.ASSET, action = "查看资产详情", write = false)
    public R<AdminListingVO> byId(@PathVariable Long id) {
        return R.ok(service.byId(id));
    }

    @Operation(summary = "审核列表", description = "只返回提交过审核的发布")
    @GetMapping("/review")
    @RequirePermission(value = AdminPermission.REVIEW, action = "查看资产审核列表", write = false)
    public R<List<AdminListingVO>> reviewList(@RequestParam(required = false) String status) {
        return R.ok(service.reviewList(status));
    }

    @Operation(summary = "新增或编辑发布", description = "资产只建一次，改价与上下架不产生新资产")
    @PostMapping
    @RequirePermission(value = AdminPermission.ASSET, action = "发布或编辑资产")
    public R<AdminListingVO> save(@Valid @RequestBody ListingSaveRequest request) {
        return R.ok(service.save(request));
    }

    @Operation(summary = "变更状态", description = "上架 / 草稿 / 下架（原因必填）/ 关闭")
    @PutMapping("/{id}/status")
    @RequirePermission(value = AdminPermission.ASSET, action = "变更资产状态")
    public R<Void> changeStatus(@PathVariable Long id,
                                @RequestBody StatusRequest request) {
        service.changeStatus(id, request.status(), request.reason());
        return R.ok();
    }

    @Operation(summary = "审核资产", description = "通过即上架；驳回必填原因并退回草稿")
    @PutMapping("/{id}/review")
    @RequirePermission(value = AdminPermission.REVIEW, action = "审核资产上架")
    public R<Void> review(@PathVariable Long id, @RequestBody ReviewRequest request) {
        service.review(id, Boolean.TRUE.equals(request.approved()), request.remark());
        return R.ok();
    }

    @Operation(summary = "删除到回收站")
    @DeleteMapping("/{id}")
    @RequirePermission(value = AdminPermission.ASSET, action = "删除资产")
    public R<Void> delete(@PathVariable Long id, @RequestParam(required = false) String reason) {
        service.delete(id, reason);
        return R.ok();
    }

    @Operation(summary = "批量删除到回收站")
    @PostMapping("/batch-delete")
    @RequirePermission(value = AdminPermission.ASSET, action = "批量删除资产")
    public R<Void> batchDelete(@RequestBody IdsRequest request) {
        service.batchDelete(request.ids());
        return R.ok();
    }

    /**
     * 彻底删除（仅在回收站内的发布）。
     *
     * <p>与「删除到回收站」是两件事：前者不可恢复，只给 SYSTEM / SUPER；
     * 后者是运营日常操作，ASSET 权限即可。分开授权，避免误点造成数据永久丢失。
     */
    @Operation(summary = "彻底删除", description = "仅限回收站内；有成交线索时拒绝；同时清理收藏/浏览/提醒。仅 SYSTEM/SUPER")
    @DeleteMapping("/{id}/purge")
    @RequirePermission(value = AdminPermission.ASSET, action = "彻底删除资产")
    public R<Void> purge(@PathVariable Long id) {
        service.purge(id, AuthContext.get());
        return R.ok();
    }

    @Operation(summary = "批量彻底删除", description = "逐条处理，返回 purged 与 skipped 原因。仅 SYSTEM/SUPER")
    @PostMapping("/batch-purge")
    @RequirePermission(value = AdminPermission.ASSET, action = "批量彻底删除资产")
    public R<Map<String, Object>> batchPurge(@RequestBody IdsRequest request) {
        return R.ok(service.batchPurge(request.ids(), AuthContext.get()));
    }

    @Operation(summary = "清理超期回收站", description = "与定时任务 trashExpired 同一口径（默认 30 天），返回清理条数")
    @PostMapping("/purge-expired")
    @RequirePermission(value = AdminPermission.ASSET, action = "清理超期回收站")
    public R<Map<String, Object>> purgeExpired() {
        int count = service.purgeExpiredNow(AuthContext.get());
        Map<String, Object> data = new HashMap<>();
        data.put("count", count);
        return R.ok(data);
    }

    /**
     * 督促发布主体自行提交审核。
     *
     * <p>**刻意不提供"后台代企业提交审核"的接口**：提交审核是发布方对信息真实性
     * 负责的意思表示，平台代交会让责任边界糊掉，也会把未定稿的内容推进审核队列。
     */
    @Operation(summary = "督促提交审核", description = "只发站内信 + 写审计，24 小时防重；不改变资产状态与审核结论")
    @PostMapping("/{id}/remind-review")
    @RequirePermission(value = AdminPermission.ASSET, action = "督促提交审核")
    public R<Void> remindReview(@PathVariable Long id) {
        service.remindReview(id, AuthContext.get());
        return R.ok();
    }

    @Operation(summary = "从回收站恢复", description = "恢复后回到草稿，不直接变在售")
    @PostMapping("/{id}/restore")
    @RequirePermission(value = AdminPermission.ASSET, action = "恢复资产")
    public R<Void> restore(@PathVariable Long id) {
        service.restore(id);
        return R.ok();
    }

    /**
     * 标记成交（资产侧入口）。
     *
     * <p>{@code fromLock=true} 对应「用户抢先锁定 → 运营确认成交」，要求当前是 LOCKED；
     * false 对应在售资产直接标记成交。两者共用一套事务，避免状态机漂移。
     */
    @Operation(summary = "标记成交", description = "发布置 DEALT、关闭同标的进行中线索；锁定成交把买受人线索置 DEAL；运营管理员备注必填")
    @PutMapping("/{id}/deal")
    @RequirePermission(value = AdminPermission.ASSET, action = "标记资产成交")
    public R<Void> deal(@PathVariable Long id, @RequestBody(required = false) DealRequest request) {
        service.dealByListing(id,
                request == null ? null : request.remark(),
                request != null && Boolean.TRUE.equals(request.fromLock()),
                AuthContext.get());
        return R.ok();
    }

    /** 状态变更请求 */
    public record StatusRequest(String status, String reason) {
    }

    /** 成交请求 */
    public record DealRequest(String remark, Boolean fromLock) {
    }

    /** 审核请求 */
    public record ReviewRequest(Boolean approved, String remark) {
    }

    /** 批量删除请求 */
    public record IdsRequest(List<Long> ids) {
    }
}
