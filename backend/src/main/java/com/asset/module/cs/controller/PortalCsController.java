package com.asset.module.cs.controller;

import com.asset.common.api.PageData;
import com.asset.common.api.R;
import com.asset.module.cs.dto.CsDtos;
import com.asset.module.cs.service.CsService;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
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

import java.util.Map;

/**
 * 用户端客服工单。
 *
 * <p>所有接口都必须登录；归属只认 token，请求体里没有 user_id 字段。
 */
@Tag(name = "前台-客服工单", description = "用户提交咨询、追加回复、查看工单")
@RestController
@RequestMapping("/api/cs")
public class PortalCsController {

    private final CsService service;
    private final CsSseService sse;

    public PortalCsController(CsService service, CsSseService sse) {
        this.service = service;
        this.sse = sse;
    }

    @Operation(summary = "客服消息提醒（SSE）", description = "只推有更新的元数据，正文回 REST 详情读取")
    @GetMapping(value = "/events", produces = "text/event-stream")
    public SseEmitter events() {
        return sse.subscribeUser(currentUserId());
    }

    @Operation(summary = "发起咨询")
    @PostMapping("/tickets")
    public R<Map<String, Object>> create(@RequestBody CsDtos.CreateRequest request) {
        Long id = service.create(currentUserId(), request);
        return R.ok(Map.of("id", id));
    }

    @Operation(summary = "我的工单列表")
    @GetMapping("/tickets")
    public R<PageData<CsDtos.TicketVO>> list(@RequestParam(required = false) String status,
                                             @RequestParam(required = false) Integer page,
                                             @RequestParam(required = false) Integer size) {
        return R.ok(service.listMine(currentUserId(), status, page, size));
    }

    @Operation(summary = "我的未读咨询数（右下角客服图标角标）")
    @GetMapping("/unread")
    public R<CsDtos.UnreadVO> unread() {
        return R.ok(new CsDtos.UnreadVO(service.myUnread(currentUserId())));
    }

    @Operation(summary = "工单详情", description = "只允许本人查看；内部备注不下发")
    @GetMapping("/tickets/{id}")
    public R<CsDtos.DetailVO> detail(@PathVariable Long id) {
        return R.ok(service.detailMine(currentUserId(), id));
    }

    @Operation(summary = "追加回复")
    @PostMapping("/tickets/{id}/reply")
    public R<Void> reply(@PathVariable Long id, @RequestBody CsDtos.ReplyRequest request) {
        service.replyMine(currentUserId(), id, request == null ? null : request.content());
        return R.ok();
    }

    @Operation(summary = "关闭咨询")
    @PatchMapping("/tickets/{id}/close")
    public R<Void> close(@PathVariable Long id) {
        service.closeMine(currentUserId(), id);
        return R.ok();
    }

    private Long currentUserId() {
        AdminPrincipal principal = AuthContext.get();
        if (principal == null || principal.accountId() == null) {
            throw com.asset.common.exception.BusinessException.unauthorized("请先登录");
        }
        return principal.accountId();
    }
}
