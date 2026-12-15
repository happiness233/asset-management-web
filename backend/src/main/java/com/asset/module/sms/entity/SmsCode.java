package com.asset.module.sms.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 短信验证码（表 {@code sys_sms_code}）。
 *
 * <p>库里**不存明文验证码**：{@code code} 列存 {@code sha256(phone + ":" + scene + ":" + code)}，
 * 与密码找回的重置码同一口径。验证码 6 位数字空间很小，所以真正防穷举靠的是
 * {@code attempts}（错 5 次作废）+ 发送频控 + 5 分钟过期，而不是哈希本身。
 */
@TableName("sys_sms_code")
public class SmsCode {

    public static final String REGISTER = "REGISTER";
    public static final String LOGIN = "LOGIN";
    public static final String RESET_PASSWORD = "RESET_PASSWORD";
    public static final String BIND_PHONE = "BIND_PHONE";
    /** 自助改密的二次验证：改密码前先验证当前绑定手机 */
    public static final String CHANGE_PASSWORD = "CHANGE_PASSWORD";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String phone;

    /** 验证码哈希，不是明文 */
    private String code;

    private String scene;

    /** 0 未使用 1 已使用/已作废 */
    private Integer used;

    /** 校验失败次数：到 5 次即作废 */
    private Integer attempts;

    private LocalDateTime expireAt;

    private String ip;

    private LocalDateTime createdAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getPhone() {
        return phone;
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getScene() {
        return scene;
    }

    public void setScene(String scene) {
        this.scene = scene;
    }

    public Integer getUsed() {
        return used;
    }

    public void setUsed(Integer used) {
        this.used = used;
    }

    public Integer getAttempts() {
        return attempts;
    }

    public void setAttempts(Integer attempts) {
        this.attempts = attempts;
    }

    public LocalDateTime getExpireAt() {
        return expireAt;
    }

    public void setExpireAt(LocalDateTime expireAt) {
        this.expireAt = expireAt;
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
}
