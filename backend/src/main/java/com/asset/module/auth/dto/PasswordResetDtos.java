package com.asset.module.auth.dto;

/**
 * 密码找回的请求/响应体。
 *
 * <p>匿名接口（申请 / 查进度 / 重置）只返回必要信息：
 * 状态、时间、驳回原因。**不返回账号是否存在**——信息不匹配与匹配成功返回同一个形状，
 * 否则这个入口就成了"账号探测器"。
 */
public final class PasswordResetDtos {

    private PasswordResetDtos() {
    }

    /** 提交申请：账号 + 注册手机号 + 证件后四位 */
    public record ApplyRequest(String username, String contactPhone, String identityTail, String note) {
    }

    /** 无论是否匹配都返回同一个结构；requestNo 用于后续查进度 */
    public record ApplyResult(String requestNo, String tip) {
    }

    /** 查进度 */
    public record StatusVO(String requestNo, String status, String statusText,
                           String createdAt, String reviewedAt, String remark, String tip) {
    }

    /** 用重置码设置新密码 */
    public record ConfirmRequest(String requestNo, String phoneTail, String code, String newPassword) {
    }

    // ---------------- 手机验证码自助重置（v5.100） ----------------

    /** 发送验证码：只填手机号，账号由服务端按手机号反查 */
    public record SmsSendRequest(String phone) {
    }

    /**
     * 发码结果。
     *
     * <p>**无论手机号是否注册都返回同一形状**：{@code message} 一律是
     * "若该手机号已注册，验证码已发送"，否则这个匿名接口就成了手机号探测器。
     */
    public record SmsSendResult(boolean sent, String message, int expireSeconds, int resendSeconds) {
    }

    /** 校验验证码换一次性票据 */
    public record SmsVerifyRequest(String phone, String code) {
    }

    /**
     * 换票结果：{@code ticket} 只用于紧接着的改密，10 分钟有效、一次性。
     * 不返回 token——验证码只证明"手机在手"，不代表已登录。
     */
    public record SmsTicketVO(String requestNo, String ticket, String expiresAt, String tip) {
    }

    /** 凭票据设置新密码 */
    public record SmsConfirmRequest(String requestNo, String ticket, String newPassword) {
    }

    /** 后台列表行 */
    public record AdminRowVO(Long id, String requestNo, String username, String userType,
                             String contactPhone, String identityTail, String note,
                             String source, String sourceText,
                             String status, String statusText, String invalidReason,
                             String reviewRemark, String reviewedBy, String reviewedAt,
                             String resetExpiresAt, String usedAt, String createdAt) {
    }

    /** 批准后返回的明文重置码——**只此一次**，后台需当面/电话告知用户 */
    public record ApproveResult(String code, String expiresAt, String username, String phone) {
    }

    public record RejectRequest(String remark) {
    }
}
