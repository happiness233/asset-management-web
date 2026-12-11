package com.asset.module.usercenter.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 我的关注（表 {@code sys_favorite}）。
 *
 * <p>唯一键是 {@code (user_id, asset_id)}：一个人关注的是一个「资产」，
 * 不是某一次发布。前端按 listingId 传，服务端同时落 listing_id 便于列表查询。
 */
@Data
@TableName("sys_favorite")
public class Favorite {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long assetId;

    private Long listingId;

    private LocalDateTime createdAt;
}
