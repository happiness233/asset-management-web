package com.asset.module.feature.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 功能开关（表 {@code sys_feature_switch}）。
 *
 * <p>只存**状态**，不存名称与父子关系：功能码是代码里登记的常量（{@code FeatureCatalog}），
 * 改名字、加子功能都要改代码，放到库里只会造成两边不一致。
 */
@TableName("sys_feature_switch")
public class FeatureSwitch {

    /** 功能码，与 {@code FeatureCatalog} 一一对应 */
    @TableId(type = IdType.INPUT)
    private String code;

    /** ON / READONLY / OFF */
    private String state;

    /** 停用原因：前台维护页会原样展示，必填 */
    private String reason;

    /** 预计恢复日期，可空 */
    private LocalDate eta;

    /** 维护时段开始（仅 SITE_MAINTENANCE 行使用），到点自动开启维护 */
    private LocalDateTime windowStart;

    /** 维护时段结束（仅 SITE_MAINTENANCE 行使用），到点自动关闭维护 */
    private LocalDateTime windowEnd;

    private String updatedBy;

    private LocalDateTime updatedAt;

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getState() {
        return state;
    }

    public void setState(String state) {
        this.state = state;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public LocalDate getEta() {
        return eta;
    }

    public void setEta(LocalDate eta) {
        this.eta = eta;
    }

    public LocalDateTime getWindowStart() {
        return windowStart;
    }

    public void setWindowStart(LocalDateTime windowStart) {
        this.windowStart = windowStart;
    }

    public LocalDateTime getWindowEnd() {
        return windowEnd;
    }

    public void setWindowEnd(LocalDateTime windowEnd) {
        this.windowEnd = windowEnd;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public void setUpdatedBy(String updatedBy) {
        this.updatedBy = updatedBy;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
