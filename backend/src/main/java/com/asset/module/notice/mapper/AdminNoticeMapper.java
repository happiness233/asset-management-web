package com.asset.module.notice.mapper;

import com.asset.module.notice.entity.AdminNotice;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 协同消息 Mapper。
 *
 * <p>已读表 {@code sys_admin_notice_read} 是 **(notice_id, account_id) 复合主键**，
 * 没有代理主键，MyBatis-Plus 的 {@code BaseMapper} 用不了（它要求单一 {@code @TableId}）。
 * 所以已读相关的三个动作直接用注解 SQL，靠主键冲突来保证「重复点击不报错」。
 */
@Mapper
public interface AdminNoticeMapper extends BaseMapper<AdminNotice> {

    @Insert("INSERT IGNORE INTO sys_admin_notice_read (notice_id, account_id, read_at)"
            + " VALUES (#{noticeId}, #{accountId}, NOW())")
    int markRead(@Param("noticeId") Long noticeId, @Param("accountId") Long accountId);

    /**
     * 本人标记为已读、且尚未清空的 notice_id。
     *
     * <p>{@code cleared=1} 的记录仍留在表里（否则会变回未读），但查询时一律排除，
     * 这样「清空已读」只对本人生效，不影响其他管理员。
     */
    @Select("SELECT notice_id FROM sys_admin_notice_read WHERE account_id = #{accountId} AND cleared = 0")
    List<Long> readNoticeIds(@Param("accountId") Long accountId);

    /** 手动清空已读：只标记本人已读过的那些，不动通知本体、不动别人的已读 */
    @Update("UPDATE sys_admin_notice_read SET cleared = 1"
            + " WHERE account_id = #{accountId} AND cleared = 0")
    int clearRead(@Param("accountId") Long accountId);

    /**
     * 定时清理：删除创建时间早于截止时间、且已读过的通知本体。
     *
     * <p>口径是「超期 + 至少一人已读」：完全没人读的说明还有人在等这条待办，
     * 保留；已读过的说明至少被处理过一轮，加上真正的待办事实源在业务模块
     * （审核中心 / 解封页 / 客服工作台），通知本体删掉不影响业务处理。
     */
    @Delete("DELETE FROM sys_admin_notice WHERE created_at < #{cutoff}"
            + " AND EXISTS (SELECT 1 FROM sys_admin_notice_read r WHERE r.notice_id = sys_admin_notice.id)")
    int deleteExpiredRead(@Param("cutoff") LocalDateTime cutoff);

    /** 删除通知本体后清理其所有已读关联（含 cleared=1 的），避免留孤儿 */
    @Delete("DELETE FROM sys_admin_notice_read WHERE notice_id NOT IN (SELECT id FROM sys_admin_notice)")
    int deleteOrphanReads();

    @Insert("INSERT IGNORE INTO sys_admin_notice_read (notice_id, account_id, read_at)"
            + " SELECT id, #{accountId}, NOW() FROM sys_admin_notice"
            + " WHERE (to_account_ids IS NOT NULL AND JSON_CONTAINS(to_account_ids, #{accountIdText}))"
            + "    OR (to_account_ids IS NULL AND (target_role = 'ALL' OR target_role = #{role}))")
    int markAllRead(@Param("accountId") Long accountId,
                    @Param("accountIdText") String accountIdText,
                    @Param("role") String role);
}
