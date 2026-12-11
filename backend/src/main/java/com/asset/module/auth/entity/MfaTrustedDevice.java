package com.asset.module.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 动态口令的信任设备（表 {@code sys_mfa_trusted_device}）。
 *
 * <p>只存令牌的 SHA-256：令牌等价于"在这台设备上免二次验证"，明文一旦落库，
 * 拖库就等于拿到了所有管理员的敏感操作能力。
 */
@TableName("sys_mfa_trusted_device")
public class MfaTrustedDevice {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long accountId;

    /** 设备令牌的 SHA-256（十六进制） */
    private String tokenHash;

    private String deviceLabel;

    private String ip;

    /** 最近一次使用时的 IP：与签发时不一致说明换了网络，会记审计并通知本人 */
    private String lastIp;

    /** 最近一次 IP 变化的时间 */
    private LocalDateTime lastIpChangedAt;

    private String userAgent;

    private LocalDateTime createdAt;

    private LocalDateTime lastUsedAt;

    private LocalDateTime expiresAt;

    private LocalDateTime revokedAt;

    private String revokedReason;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getAccountId() {
        return accountId;
    }

    public void setAccountId(Long accountId) {
        this.accountId = accountId;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public void setTokenHash(String tokenHash) {
        this.tokenHash = tokenHash;
    }

    public String getDeviceLabel() {
        return deviceLabel;
    }

    public void setDeviceLabel(String deviceLabel) {
        this.deviceLabel = deviceLabel;
    }

    public String getIp() {
        return ip;
    }

    public void setIp(String ip) {
        this.ip = ip;
    }

    public String getLastIp() {
        return lastIp;
    }

    public void setLastIp(String lastIp) {
        this.lastIp = lastIp;
    }

    public LocalDateTime getLastIpChangedAt() {
        return lastIpChangedAt;
    }

    public void setLastIpChangedAt(LocalDateTime lastIpChangedAt) {
        this.lastIpChangedAt = lastIpChangedAt;
    }

    public String getUserAgent() {
        return userAgent;
    }

    public void setUserAgent(String userAgent) {
        this.userAgent = userAgent;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getLastUsedAt() {
        return lastUsedAt;
    }

    public void setLastUsedAt(LocalDateTime lastUsedAt) {
        this.lastUsedAt = lastUsedAt;
    }

    public LocalDateTime getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(LocalDateTime expiresAt) {
        this.expiresAt = expiresAt;
    }

    public LocalDateTime getRevokedAt() {
        return revokedAt;
    }

    public void setRevokedAt(LocalDateTime revokedAt) {
        this.revokedAt = revokedAt;
    }

    public String getRevokedReason() {
        return revokedReason;
    }

    public void setRevokedReason(String revokedReason) {
        this.revokedReason = revokedReason;
    }
}
