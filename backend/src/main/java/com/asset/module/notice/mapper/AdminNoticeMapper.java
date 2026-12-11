package com.asset.module.notice.mapper;

import com.asset.module.notice.entity.AdminNotice;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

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

    @Select("SELECT notice_id FROM sys_admin_notice_read WHERE account_id = #{accountId}")
    List<Long> readNoticeIds(@Param("accountId") Long accountId);

    @Insert("INSERT IGNORE INTO sys_admin_notice_read (notice_id, account_id, read_at)"
            + " SELECT id, #{accountId}, NOW() FROM sys_admin_notice"
            + " WHERE (to_account_ids IS NOT NULL AND JSON_CONTAINS(to_account_ids, #{accountIdText}))"
            + "    OR (to_account_ids IS NULL AND (target_role = 'ALL' OR target_role = #{role}))")
    int markAllRead(@Param("accountId") Long accountId,
                    @Param("accountIdText") String accountIdText,
                    @Param("role") String role);
}
