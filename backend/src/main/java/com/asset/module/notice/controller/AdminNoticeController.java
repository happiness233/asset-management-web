package com.asset.module.notice.controller;

import com.asset.common.api.R;
import com.asset.module.notice.dto.NoticeDtos;
import com.asset.module.notice.service.AdminNoticeService;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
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
 * 后台协同消息接口。
 *
 * <p>不加 {@code @RequirePermission}：这是管理员之间的沟通通道，不应因为某个运营
 * 只有「审核」权限就收不到别人发来的消息。路径本身已由 {@code /api/admin/**}
 * 限定为 ADMIN 角色。
 *
 * <p>接收范围一律由服务端按 token 判定，接口不收「查看谁的消息」这种参数。
 */
@Tag(name = "后台-协同消息", description = "管理员待办与层级沟通，与用户站内信分表")
@RestController
@RequestMapping("/api/admin/notices")
public class AdminNoticeController {

    private final AdminNoticeService service;

    public AdminNoticeController(AdminNoticeService service) {
        this.service = service;
    }

    @Operation(summary = "协同消息列表", description = "只返回当前管理员有权接收的消息；read 是按本人计算的")
    @GetMapping
    public R<List<NoticeDtos.NoticeVO>> list() {
        AdminPrincipal me = AuthContext.require();
        return R.ok(service.list(me.accountId(), me.adminRole()));
    }

    @Operation(summary = "未读数（顶栏角标）")
    @GetMapping("/unread-count")
    public R<Map<String, Object>> unreadCount() {
        AdminPrincipal me = AuthContext.require();
        return R.ok(Map.of("count", service.unreadCount(me.accountId(), me.adminRole())));
    }

    @Operation(summary = "标记单条已读", description = "重复点击幂等；不是自己的消息返回 404 而不是 403")
    @PutMapping("/{id}/read")
    public R<Void> read(@PathVariable Long id) {
        AdminPrincipal me = AuthContext.require();
        service.markRead(me.accountId(), id);
        return R.ok();
    }

    @Operation(summary = "全部标记已读")
    @PutMapping("/read-all")
    public R<Map<String, Object>> readAll() {
        AdminPrincipal me = AuthContext.require();
        int count = service.markAllRead(me.accountId(), me.adminRole());
        return R.ok(Map.of("count", count));
    }

    @Operation(summary = "清空已读", description = "只把本人已读消息从自己列表隐藏，不影响通知本体与其他管理员")
    @PutMapping("/read-clear")
    public R<Map<String, Object>> clearRead() {
        AdminPrincipal me = AuthContext.require();
        int count = service.clearRead(me);
        return R.ok(Map.of("count", count));
    }

    @Operation(summary = "发送协同消息", description = "指定接收人时忽略广播范围；接收人必须是启用中的管理员")
    @PostMapping
    public R<Void> send(@Valid @RequestBody NoticeDtos.SendRequest request) {
        service.send(AuthContext.require(), request);
        return R.ok();
    }

    @Operation(summary = "可选接收人", description = "只返回启用中的管理员，不含手机号等敏感信息")
    @GetMapping("/contacts")
    public R<List<NoticeDtos.ContactVO>> contacts() {
        return R.ok(service.contacts());
    }
}
