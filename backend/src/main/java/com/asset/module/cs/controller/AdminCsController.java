package com.asset.module.cs.controller;

import com.asset.common.api.PageData;
import com.asset.common.api.R;
import com.asset.module.cs.dto.CsDtos;
import com.asset.module.cs.service.CsService;
import com.asset.security.AdminPermission;
import com.asset.security.AuthContext;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.asset.module.cs.service.CsSseService;

/**
 * 后台客服工作台。
 *
 * <p>只给开通 `SERVICE` 模块的坐席使用；SYSTEM / SUPER 天然拥有全部模块。
 */
@Tag(name = "后台-客服工作台", description = "工单认领、回复、内部备注与关闭")
@RestController
@RequestMapping("/api/admin/cs")
public class AdminCsController {

    private final CsService service;
    private final CsSseService sse;

    public AdminCsController(CsService service, CsSseService sse) {
        this.service = service;
        this.sse = sse;
    }

    @Operation(summary = "坐席工单提醒（SSE）", description = "只推有更新，能看哪些工单仍由 REST 列表的数据范围决定")
    @GetMapping(value = "/events", produces = "text/event-stream")
    @RequirePermission(value = AdminPermission.SERVICE, action = "订阅客服提醒", write = false)
    public SseEmitter events() {
        return sse.subscribeAdmin();
    }

    @Operation(summary = "工单列表", description = "按状态 / 认领人 / 未读筛选，并按 scopeRegions 收敛")
    @GetMapping("/tickets")
    @RequirePermission(value = AdminPermission.SERVICE, action = "查看客服工单", write = false)
    public R<PageData<CsDtos.TicketVO>> list(@RequestParam(required = false) String status,
                                             @RequestParam(required = false) Long handlerId,
                                             @RequestParam(required = false) Boolean onlyUnread,
                                             @RequestParam(required = false) Integer page,
                                             @RequestParam(required = false) Integer size) {
        return R.ok(service.adminList(status, handlerId, onlyUnread, page, size));
    }

    @Operation(summary = "坐席未读工单数")
    @GetMapping("/unread")
    @RequirePermission(value = AdminPermission.SERVICE, action = "查看客服工单", write = false)
    public R<CsDtos.UnreadVO> unread() {
        return R.ok(new CsDtos.UnreadVO(service.adminUnread()));
    }

    @Operation(summary = "工单详情", description = "坐席可见内部备注")
    @GetMapping("/tickets/{id}")
    @RequirePermission(value = AdminPermission.SERVICE, action = "查看客服工单", write = false)
    public R<CsDtos.DetailVO> detail(@PathVariable Long id) {
        return R.ok(service.adminDetail(id));
    }

    @Operation(summary = "认领 / 转交")
    @PostMapping("/tickets/{id}/assign")
    @RequirePermission(value = AdminPermission.SERVICE, action = "认领客服工单")
    public R<Void> assign(@PathVariable Long id, @RequestBody(required = false) CsDtos.AssignRequest request) {
        service.assign(id, AuthContext.get(), request == null ? null : request.handlerId());
        return R.ok();
    }

    @Operation(summary = "回复 / 内部备注")
    @PostMapping("/tickets/{id}/reply")
    @RequirePermission(value = AdminPermission.SERVICE, action = "回复客服工单")
    public R<Void> reply(@PathVariable Long id, @RequestBody CsDtos.ReplyRequest request) {
        boolean internal = request != null && Boolean.TRUE.equals(request.internalOnly());
        service.replyAdmin(id, AuthContext.get(), request == null ? null : request.content(), internal);
        return R.ok();
    }

    @Operation(summary = "关闭工单")
    @PatchMapping("/tickets/{id}/close")
    @RequirePermission(value = AdminPermission.SERVICE, action = "关闭客服工单")
    public R<Void> close(@PathVariable Long id, @RequestBody(required = false) CsDtos.CloseRequest request) {
        service.closeAdmin(id, AuthContext.get(), request == null ? null : request.result());
        return R.ok();
    }

    @Operation(summary = "重新打开")
    @PatchMapping("/tickets/{id}/reopen")
    @RequirePermission(value = AdminPermission.SERVICE, action = "重开客服工单")
    public R<Void> reopen(@PathVariable Long id) {
        service.reopen(id, AuthContext.get());
        return R.ok();
    }
}
