package com.asset.module.portal.mapper;

import com.asset.module.portal.entity.Listing;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Delete;

import java.util.List;

/** 发布 Mapper */
@Mapper
public interface ListingMapper extends BaseMapper<Listing> {

    /**
     * 按 ID 批量查询，**包含已逻辑删除的发布**。
     *
     * <p>只给后台线索聚合用：标的进了回收站，挂在它上面的线索仍然要跟进，
     * 卡片得显示「标的已删除」而不是整条消失——全局逻辑删除会把它们一起过滤掉，
     * 所以这里绕开 @TableLogic 单独写一条。
     */
    @Select("<script>SELECT * FROM listing WHERE id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    List<Listing> selectByIdsIncludingDeleted(@Param("ids") List<Long> ids);

    /** 回收站：@TableLogic 会把 deleted=1 全部过滤掉，只能单独写一条 */
    @Select("SELECT * FROM listing WHERE deleted = 1 ORDER BY deleted_at DESC")
    List<Listing> selectDeleted();

    /** 单条查询（含已删除），恢复时用 */
    @Select("SELECT * FROM listing WHERE id = #{id} LIMIT 1")
    Listing selectByIdIncludingDeleted(@Param("id") Long id);

    /**
     * 从回收站恢复。
     *
     * <p>必须写裸 SQL：{@code @TableLogic} 会给所有 update 语句自动补 {@code deleted = 0}，
     * 而恢复的对象恰恰是 {@code deleted = 1} 的行——用 wrapper 更新会匹配 0 行，
     * 接口返回 200 但什么都没变（这次实测就踩了：恢复后还是 CLOSED + deleted=1）。
     */
    @Update("UPDATE listing SET deleted = 0, deleted_at = NULL, delete_reason = NULL,"
            + " deleted_by = NULL, status = 'DRAFT' WHERE id = #{id}")
    int restoreById(@Param("id") Long id);

    /** 回收站里超过保留期的行（裸 SQL：@TableLogic 会过滤掉 deleted=1） */
    @Select("SELECT * FROM listing WHERE deleted = 1 AND deleted_at IS NOT NULL"
            + " AND deleted_at < DATE_SUB(NOW(), INTERVAL #{days} DAY)")
    List<Listing> selectExpiredDeleted(@Param("days") int days);

    /**
     * 物理删除（只允许删已进回收站的行）。
     *
     * <p>条件里带 {@code deleted = 1}：就算调用方传错 id，也删不掉一条在售资产。
     */
    @Delete("DELETE FROM listing WHERE id = #{id} AND deleted = 1")
    int purgeById(@Param("id") Long id);

    // ------------------------------------------------------------------
    //  彻底删除时的从属数据清理
    //  MySQL 侧没有外键约束，这些表都是逻辑关联；不清理会留下指向不存在标的的死链
    //  （「我的关注」点进去 404、开拍提醒还在推一个已删除的场次）。
    //  线索不在这里删：它是业务凭证，成交与跟进记录必须可追溯。
    // ------------------------------------------------------------------

    @Delete("DELETE FROM sys_favorite WHERE listing_id = #{id}")
    int purgeFavorites(@Param("id") Long id);

    @Delete("DELETE FROM sys_view_history WHERE listing_id = #{id}")
    int purgeViewHistory(@Param("id") Long id);

    @Delete("DELETE FROM sys_auction_reminder WHERE listing_id = #{id}")
    int purgeAuctionReminders(@Param("id") Long id);
}
