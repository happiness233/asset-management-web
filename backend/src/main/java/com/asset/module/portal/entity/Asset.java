package com.asset.module.portal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 资产主数据（表 {@code asset}）。
 *
 * <p>一份事实、可被多次多种形式发布：资产本身不承载价格与状态，
 * 出售 / 招商 / 法拍都是 {@code listing} 上的行，改价、下架、成交都不动这张表。
 *
 * <p>{@code images} / {@code attachments} 是 JSON 列，这里存字符串，
 * 由 {@code AssetVO} 负责解析成数组——不在实体里做展示层适配。
 */
@Data
@TableName("asset")
public class Asset {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 资产编号（业务唯一） */
    private String assetCode;

    private String name;

    /** 资产类型（字典 asset_category） */
    private String category;

    /** 旧版单级地区枚举，保留兼容 */
    private String region;

    /** 三级行政区划（GB/T 2260） */
    private String provinceCode;

    private String cityCode;

    private String districtCode;

    /** 冗余完整地区名：「浙江省 / 杭州市 / 西湖区」 */
    private String regionPath;

    private String address;

    private java.math.BigDecimal longitude;

    private java.math.BigDecimal latitude;

    /** 建筑面积（㎡） */
    private java.math.BigDecimal area;

    private String floorInfo;

    private Integer yearBuilt;

    private String orientation;

    private String structure;

    /** 权属人 / 产权单位（前台按规则脱敏展示） */
    private String ownerName;

    /** 产权证号（仅后台可见） */
    private String certNo;

    private String coverUrl;

    /** 图片地址 JSON 数组 */
    private String images;

    /** 附件 JSON 数组 [{name,url}] */
    private String attachments;

    private String description;

    /** 内部备注，不对前台展示 */
    private String remark;

    /** DRAFT / ONLINE / OFFLINE */
    private String status;

    /** 发布主体账号 ID */
    private Long ownerAccountId;

    private Long createdBy;

    @TableLogic
    private Integer deleted;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
