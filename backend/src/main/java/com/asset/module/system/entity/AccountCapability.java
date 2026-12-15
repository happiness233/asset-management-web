package com.asset.module.system.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 账号类型能力标签（表 {@code sys_account_capability}）。
 *
 * <p>个人账号 / 企业账号各自展示哪些能力标签，后台可增删改。
 * 只影响展示，不改变 role / user_type 内部码与权限判断。
 */
@Data
@TableName("sys_account_capability")
public class AccountCapability {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** PERSONAL / ENTERPRISE */
    private String accountCode;

    /** 展示文案，如「资产委托」 */
    private String label;

    /** 越小越靠前 */
    private Integer sortNo;

    /** 1 展示 / 0 隐藏 */
    private Integer enabled;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
