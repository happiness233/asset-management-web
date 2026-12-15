package com.asset.module.usercenter.dto;

import com.asset.module.lead.dto.LeadVO;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 前台个人中心（A 组）的请求体与视图对象。
 *
 * <p>字段名与前端 {@code api/index.ts} 里已有的类型逐字对齐：
 * 消息是 {@code MessageItem}、浏览记录是 {@code HistoryItem}、
 * 意向资产是 {@code MyLeadGroupVO}、概览是 {@code fetchMyOverview} 的内联对象。
 * 接入真实接口不改页面，所以**是后端适配前端**，不是反过来。
 */
public final class MyDtos {

    private MyDtos() {
    }

    /** 站内信：sys_message 的 msg_type / is_read 映射成前端的 type / read */
    public record MessageVO(
            Long id,
            Long userId,
            String type,
            String title,
            String content,
            @JsonProperty("read") boolean read,
            String createdAt,
            String link
    ) {
    }

    /** 浏览记录 */
    public record HistoryVO(
            Long listingId,
            String title,
            String publishType,
            String coverUrl,
            String viewedAt
    ) {
    }

    /** toggleFavorite 的返回：页面用 favorited 回写按钮，total 备用 */
    public record FavoriteResult(boolean favorited, int total) {
    }

    /** setAuctionReminder 的返回 */
    public record ReminderResult(boolean enabled) {
    }

    public record CountResult(int count) {
    }

    /**
     * 个人中心一次性状态快照。
     *
     * <p>为什么合并成一个接口：前端有 6 个**同步**读函数（isFavorite / isAuctionReminded /
     * listingFavoriteCount / favoriteCountOf / leadCountOf / myLeadTimesOf），
     * 其中一个还在卡片模板里调用，不可能逐个 await。真实模式改为页面加载时拉一次快照
     * 写进本地缓存，同步函数读缓存，概览也复用同一份数字，保证角标与列表口径一致。
     */
    public record MyStateVO(
            List<Long> favoriteIds,
            Map<String, Integer> favoriteCounts,
            Map<String, Integer> leadCounts,
            Map<String, Integer> myLeadTimes,
            List<Long> reminderIds,
            int favoriteCount,
            int historyCount,
            int messageUnread,
            int leadCount,
            int leadAssetCount,
            int myListingCount,
            int myListingOnline,
            int myListingPendingReview,
            String identityStatus,
            String enterpriseStatus
    ) {
    }

    /** 用户端「意向资产」聚合卡片 */
    public record MyLeadGroupVO(
            Long listingId,
            String listingTitle,
            String publishType,
            String coverUrl,
            String categoryLabel,
            BigDecimal area,
            String regionText,
            String priceText,
            String listingStatus,
            boolean listingDeleted,
            List<LeadVO> leads,
            LeadVO activeLead,
            String state,
            String latestAt,
            int totalRecords,
            int dealCount,
            int closedCount
    ) {
    }

    /**
     * 自助改密：原密码 + 新密码 + 当前手机验证码。
     *
     * <p>改密码属于高危写操作，除了原密码再要求一次"当前绑定手机"的验证码，
     * 避免账号在用户不知情时被改密（如会话被劫持、临时借用设备）。
     * 验证码绑的是当前手机号，未绑定手机号的账号无法自助改密。
     */
    public record PasswordRequest(String oldPassword, String newPassword, String code) {
    }

    /** 自助修改展示资料：只收昵称/单位名称。真实姓名由实名认证同步、手机号走换绑流程 */
    public record ProfileRequest(String nickname, String company) {
    }

    /** 换绑手机：向"当前"手机号发验证码（未接短信通道时 send 直接返回不可用原因） */
    public record PhoneCodeRequest(String newPhone) {
    }

    /** 换绑手机提交：验证码校验通过后把手机号换成 newPhone */
    public record BindPhoneRequest(String newPhone, String code) {
    }

    public record ReasonRequest(String reason) {
    }

    public record EnabledRequest(boolean enabled) {
    }

    /** 匿名自助解封申请：被封禁账号无法登录，只能凭本人凭据提交 */
    public record UnbanRequest(String username, String password, String reason) {
    }
}
