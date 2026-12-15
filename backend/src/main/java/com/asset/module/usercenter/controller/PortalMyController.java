package com.asset.module.usercenter.controller;

import com.asset.common.api.R;
import com.asset.common.exception.BusinessException;
import com.asset.module.portal.dto.ListingVO;
import com.asset.module.usercenter.dto.MyDtos;
import com.asset.module.usercenter.service.MyAccountService;
import com.asset.module.usercenter.service.MyCollectionService;
import com.asset.module.usercenter.service.MyMessageService;
import com.asset.module.usercenter.service.MyOverviewService;
import com.asset.module.usercenter.service.MyReminderService;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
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

/**
 * 前台个人中心（A 组）。
 *
 * <p>整段路径都在 {@code /api/portal/my/**}，SecurityConfig 已强制登录。
 * 所有归属只认 token：接口里没有 userId 参数，前端少传、乱传都不影响数据隔离。
 */
@Tag(name = "前台-个人中心", description = "系统消息、收藏、浏览记录、意向资产、概览、账号自助、开拍提醒")
@RestController
@RequestMapping("/api/portal/my")
public class PortalMyController {

    private final MyMessageService messageService;
    private final MyCollectionService collectionService;
    private final MyOverviewService overviewService;
    private final MyAccountService accountService;
    private final MyReminderService reminderService;

    public PortalMyController(MyMessageService messageService,
                              MyCollectionService collectionService,
                              MyOverviewService overviewService,
                              MyAccountService accountService,
                              MyReminderService reminderService) {
        this.messageService = messageService;
        this.collectionService = collectionService;
        this.overviewService = overviewService;
        this.accountService = accountService;
        this.reminderService = reminderService;
    }

    // ------------------------------------------------------------------
    //  状态快照 / 概览
    // ------------------------------------------------------------------

    @Operation(summary = "个人中心状态快照", description = "概览数字 + 收藏/提醒 ID + 各标的计数，供同步读函数缓存")
    @GetMapping({"/state", "/overview"})
    public R<MyDtos.MyStateVO> state() {
        return R.ok(overviewService.state(currentUserId()));
    }

    // ------------------------------------------------------------------
    //  系统消息
    // ------------------------------------------------------------------

    @Operation(summary = "我的站内信")
    @GetMapping("/messages")
    public R<List<MyDtos.MessageVO>> messages() {
        return R.ok(messageService.list(currentUserId()));
    }

    @Operation(summary = "标记单条已读")
    @PutMapping("/messages/{id}/read")
    public R<Void> read(@PathVariable Long id) {
        messageService.read(currentUserId(), id);
        return R.ok();
    }

    @Operation(summary = "全部标记已读")
    @PutMapping("/messages/read-all")
    public R<Void> readAll() {
        messageService.readAll(currentUserId());
        return R.ok();
    }

    @Operation(summary = "删除单条站内信")
    @DeleteMapping("/messages/{id}")
    public R<Void> deleteMessage(@PathVariable Long id) {
        messageService.delete(currentUserId(), id);
        return R.ok();
    }

    @Operation(summary = "清空站内信", description = "默认只清已读")
    @PostMapping("/messages/clear")
    public R<MyDtos.CountResult> clearMessages(@RequestParam(defaultValue = "true") boolean onlyRead) {
        return R.ok(new MyDtos.CountResult(messageService.clear(currentUserId(), onlyRead)));
    }

    // ------------------------------------------------------------------
    //  我的关注 / 浏览记录
    // ------------------------------------------------------------------

    @Operation(summary = "我的关注")
    @GetMapping("/favorites")
    public R<List<ListingVO>> favorites() {
        return R.ok(collectionService.favorites(currentUserId()));
    }

    @Operation(summary = "收藏 / 取消收藏")
    @PostMapping("/favorites/{listingId}/toggle")
    public R<MyDtos.FavoriteResult> toggleFavorite(@PathVariable Long listingId) {
        return R.ok(collectionService.toggle(currentUserId(), listingId));
    }

    @Operation(summary = "我的浏览记录")
    @GetMapping("/history")
    public R<List<MyDtos.HistoryVO>> history() {
        return R.ok(collectionService.history(currentUserId()));
    }

    @Operation(summary = "记录一次浏览")
    @PostMapping("/history/{listingId}")
    public R<Void> recordView(@PathVariable Long listingId) {
        collectionService.record(currentUserId(), listingId);
        return R.ok();
    }

    @Operation(summary = "清空浏览记录")
    @DeleteMapping("/history")
    public R<Void> clearHistory() {
        collectionService.clear(currentUserId());
        return R.ok();
    }

    @Operation(summary = "删除一条浏览记录")
    @DeleteMapping("/history/{listingId}")
    public R<Void> deleteHistory(@PathVariable Long listingId) {
        collectionService.delete(currentUserId(), listingId);
        return R.ok();
    }

    // ------------------------------------------------------------------
    //  我的意向
    // ------------------------------------------------------------------

    @Operation(summary = "我的意向资产（按标的聚合）")
    @GetMapping("/lead-groups")
    public R<List<MyDtos.MyLeadGroupVO>> leadGroups() {
        return R.ok(overviewService.leadGroups(currentUserId()));
    }

    // ------------------------------------------------------------------
    //  账号自助
    // ------------------------------------------------------------------

    @Operation(summary = "修改登录密码（需原密码 + 当前手机验证码）")
    @PutMapping("/password")
    public R<Void> changePassword(@RequestBody MyDtos.PasswordRequest req) {
        accountService.changePassword(currentUserId(), req);
        return R.ok();
    }

    @Operation(summary = "改密发码", description = "向当前绑定手机号发验证码；未接短信通道时返回不可用原因")
    @PostMapping("/password/code")
    public R<Object> sendPasswordCode(HttpServletRequest http) {
        return R.ok(accountService.sendPasswordCode(currentUserId(), clientIp(http)));
    }

    @Operation(summary = "修改展示资料", description = "昵称/单位名称；真实姓名由实名认证同步、手机号走换绑流程")
    @PutMapping("/profile")
    public R<Void> updateProfile(@RequestBody MyDtos.ProfileRequest req) {
        accountService.updateProfile(currentUserId(), req);
        return R.ok();
    }

    @Operation(summary = "换绑手机-发验证码", description = "向当前绑定手机号发码；短信通道未接入时返回不可用原因，前端据此提示")
    @PostMapping("/phone/code")
    public R<Object> sendPhoneCode(HttpServletRequest http) {
        return R.ok(accountService.sendPhoneCode(currentUserId(), clientIp(http)));
    }

    @Operation(summary = "换绑手机-提交", description = "校验当前手机收到的验证码后换成新号；接短信通道即可启用")
    @PutMapping("/phone")
    public R<Void> bindPhone(@RequestBody MyDtos.BindPhoneRequest req) {
        accountService.bindPhone(currentUserId(), req);
        return R.ok();
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        return forwarded != null && !forwarded.isBlank()
                ? forwarded.split(",")[0].trim()
                : request.getRemoteAddr();
    }

    @Operation(summary = "申请注销账号", description = "只置 PENDING，复核仍在后台")
    @PostMapping("/cancel-request")
    public R<Void> cancelRequest(@RequestBody MyDtos.ReasonRequest req) {
        accountService.cancelRequest(currentUserId(), req.reason());
        return R.ok();
    }

    @Operation(summary = "撤回注销申请")
    @PostMapping("/cancel-withdraw")
    public R<Void> cancelWithdraw() {
        accountService.cancelWithdraw(currentUserId());
        return R.ok();
    }

    // ------------------------------------------------------------------
    //  法拍开拍提醒
    // ------------------------------------------------------------------

    @Operation(summary = "我订阅的法拍场次")
    @GetMapping("/auction-reminders")
    public R<List<ListingVO>> reminders() {
        return R.ok(reminderService.listings(currentUserId()));
    }

    @Operation(summary = "订阅 / 取消开拍提醒")
    @PostMapping("/auction-reminders/{listingId}")
    public R<MyDtos.ReminderResult> toggleReminder(@PathVariable Long listingId,
                                                   @RequestBody MyDtos.EnabledRequest req) {
        return R.ok(reminderService.toggle(currentUserId(), listingId, req.enabled()));
    }

    @Operation(summary = "补推到期的开拍提醒", description = "按 (用户, 标的, 开拍时间) 幂等")
    @PostMapping("/auction-reminders/dispatch")
    public R<MyDtos.CountResult> dispatchReminders() {
        return R.ok(new MyDtos.CountResult(reminderService.dispatch(currentUserId())));
    }

    private Long currentUserId() {
        AdminPrincipal principal = AuthContext.get();
        if (principal == null || principal.accountId() == null) {
            throw BusinessException.unauthorized("请先登录");
        }
        return principal.accountId();
    }
}
