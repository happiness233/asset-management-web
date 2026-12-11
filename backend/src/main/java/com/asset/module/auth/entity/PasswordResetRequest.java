package com.asset.module.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 密码找回申请（表 {@code sys_password_reset_request}）。
 *
 * <p>短信本期不接，所以不做"验证码自助重置"，走**人工核实 + 一次性重置码**：
 * 提交申请 → 后台核对注册手机号与证件后四位 → 批准时生成 6 位重置码（客服电话告知）
 * → 用户凭码自助设置新密码。
 *
 * <p>重置码只存 `sha256(request_no + ":" + code)`，明文只在批准那一刻返回一次；
 * 过期（10 分钟）或错误 5 次即作废，避免被穷举。
 */
@TableName("sys_password_reset_request")
public class PasswordResetRequest {

    public static final String INVALID = "INVALID";
    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String USED = "USED";

    /** 人工核实（客服电话核实后给一次性重置码） */
    public static final String SOURCE_MANUAL = "MANUAL";
    /** 手机验证码自助（无人值守，7 天内不得再来一次） */
    public static final String SOURCE_SMS = "SMS";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String requestNo;

    private Long userId;

    private String username;

    private String userType;

    private String contactPhone;

    /** 证件后 4 位（身份证 / 统一社会信用代码），人工核对用 */
    private String identityTail;

    /** 来源：MANUAL 人工核实 / SMS 手机验证码自助 */
    private String source;

    private String note;

    private String status;

    /** 信息不匹配的原因（仅后台可见，不返回给提交者） */
    private String invalidReason;

    /** 核实备注 / 驳回原因；驳回时会展示给用户 */
    private String reviewRemark;

    private String resetCodeHash;

    private LocalDateTime resetExpiresAt;

    private Integer resetAttempts;

    private String reviewedBy;

    private LocalDateTime reviewedAt;

    private LocalDateTime usedAt;

    private String ip;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getRequestNo() {
        return requestNo;
    }

    public void setRequestNo(String requestNo) {
        this.requestNo = requestNo;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getUserType() {
        return userType;
    }

    public void setUserType(String userType) {
        this.userType = userType;
    }

    public String getContactPhone() {
        return contactPhone;
    }

    public void setContactPhone(String contactPhone) {
        this.contactPhone = contactPhone;
    }

    public String getIdentityTail() {
        return identityTail;
    }

    public void setIdentityTail(String identityTail) {
        this.identityTail = identityTail;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getInvalidReason() {
        return invalidReason;
    }

    public void setInvalidReason(String invalidReason) {
        this.invalidReason = invalidReason;
    }

    public String getReviewRemark() {
        return reviewRemark;
    }

    public void setReviewRemark(String reviewRemark) {
        this.reviewRemark = reviewRemark;
    }

    public String getResetCodeHash() {
        return resetCodeHash;
    }

    public void setResetCodeHash(String resetCodeHash) {
        this.resetCodeHash = resetCodeHash;
    }

    public LocalDateTime getResetExpiresAt() {
        return resetExpiresAt;
    }

    public void setResetExpiresAt(LocalDateTime resetExpiresAt) {
        this.resetExpiresAt = resetExpiresAt;
    }

    public Integer getResetAttempts() {
        return resetAttempts;
    }

    public void setResetAttempts(Integer resetAttempts) {
        this.resetAttempts = resetAttempts;
    }

    public String getReviewedBy() {
        return reviewedBy;
    }

    public void setReviewedBy(String reviewedBy) {
        this.reviewedBy = reviewedBy;
    }

    public LocalDateTime getReviewedAt() {
        return reviewedAt;
    }

    public void setReviewedAt(LocalDateTime reviewedAt) {
        this.reviewedAt = reviewedAt;
    }

    public LocalDateTime getUsedAt() {
        return usedAt;
    }

    public void setUsedAt(LocalDateTime usedAt) {
        this.usedAt = usedAt;
    }

    public String getIp() {
        return ip;
    }

    public void setIp(String ip) {
        this.ip = ip;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
