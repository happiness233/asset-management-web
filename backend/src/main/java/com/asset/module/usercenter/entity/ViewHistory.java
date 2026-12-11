package com.asset.module.usercenter.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 浏览记录（表 {@code sys_view_history}），同一账号同一发布只保留最近一次。 */
@Data
@TableName("sys_view_history")
public class ViewHistory {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long listingId;

    private Long assetId;

    private LocalDateTime viewedAt;
}
