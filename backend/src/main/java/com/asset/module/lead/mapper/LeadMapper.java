package com.asset.module.lead.mapper;

import com.asset.module.lead.entity.Lead;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 线索 Mapper */
@Mapper
public interface LeadMapper extends BaseMapper<Lead> {

    /**
     * 有线索的标的数（一张卡片 = 一个标的）。
     *
     * <p>用 {@code COUNT(DISTINCT)} 而不是把线索查出来再 set 去重：
     * 顶部数字条每次进页面都要算，不能随线索量增长而变慢。
     * 注意 {@code deleted = 0} 必须显式写——这是自定义 SQL，@TableLogic 不生效。
     *
     * <p>{@code scope} 是数据范围条件（{@link com.asset.security.DataScopeService} 生成的 EXISTS 片段），
     * 为空表示不受限。这里用 {@code ${}} 拼接的是**条件片段**而不是值，
     * 且生成前已做区域白名单校验（只允许 {@code [A-Z0-9_]}），不存在注入面。
     */
    @Select("<script>SELECT COUNT(DISTINCT listing_id) FROM `lead` WHERE deleted = 0"
            + "<if test='scope != null'> AND ${scope}</if></script>")
    long countDistinctListings(@Param("scope") String scope);

    /**
     * 今日新增线索数。
     *
     * <p>{@code CURDATE()} 用**数据库时区**：库里存的是本地时间，
     * 若改用应用服务器时间，跨时区部署时"今日"会和列表里的日期对不上。
     */
    @Select("<script>SELECT COUNT(*) FROM `lead` WHERE deleted = 0 AND DATE(created_at) = CURDATE()"
            + "<if test='scope != null'> AND ${scope}</if></script>")
    long countTodayNew(@Param("scope") String scope);
}
