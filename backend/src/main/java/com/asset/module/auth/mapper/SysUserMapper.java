package com.asset.module.auth.mapper;

import com.asset.module.auth.entity.SysUser;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 用户表 Mapper。
 *
 * <p>通用能力走 BaseMapper；登录场景单独提供 {@link #selectByUsernameIncludingDeleted}：
 * 全局逻辑删除会给所有查询自动拼 {@code deleted = 0}，导致「已注销账号」被当成
 * 「账号不存在」，用户永远不知道自己是被注销而不是记错密码。
 */
@Mapper
public interface SysUserMapper extends BaseMapper<SysUser> {

    /**
     * 按用户名查询，**包含已逻辑删除的账号**。
     * 登录流程需要据此区分「注销」与「不存在」，再做统一对外文案。
     */
    @Select("SELECT * FROM sys_user WHERE username = #{username} LIMIT 1")
    SysUser selectByUsernameIncludingDeleted(@Param("username") String username);

    /**
     * 按手机号查询（含已注销）：一手机号一账号。
     *
     * <p>{@code phone} 只是普通索引不是唯一索引，所以"手机号唯一"必须由应用层保证，
     * 查询也不能被逻辑删除过滤掉——否则注销账号还能再用同一手机号注册。
     */
    @Select("SELECT * FROM sys_user WHERE phone = #{phone} LIMIT 1")
    SysUser selectByPhone(@Param("phone") String phone);

    /** 启用中的超级管理员数量：用于阻止把最后一个超级管理员停用 / 降级 */
    @Select("SELECT COUNT(*) FROM sys_user WHERE role = 'ADMIN' AND admin_role = 'SUPER'"
            + " AND deleted = 0 AND status = 1")
    long countActiveSuperAdmins();

    /** 未删除的超级管理员数量：用于阻止把最后一个超级管理员删除 / 降级 */
    @Select("SELECT COUNT(*) FROM sys_user WHERE role = 'ADMIN' AND admin_role = 'SUPER' AND deleted = 0")
    long countSuperAdmins();

    /** 单条查询（含已注销）：恢复账号时要能看到 deleted=1 的行 */
    @Select("SELECT * FROM sys_user WHERE id = #{id} LIMIT 1")
    SysUser selectByIdIncludingDeleted(@Param("id") Long id);

    /**
     * 恢复已注销账号。
     *
     * <p>必须写裸 SQL：{@code @TableLogic} 会给所有 update 的 WHERE 自动补 {@code deleted = 0}，
     * 而恢复的对象恰恰是 {@code deleted = 1} 的行——用 wrapper 更新会匹配 0 行，
     * 接口返回 200 但账号还在回收站里（本项目第二次踩这个坑，第一次是发布恢复）。
     */
    @Update("UPDATE sys_user SET deleted = 0, deleted_at = NULL, delete_reason = NULL,"
            + " deleted_by = NULL, cancel_status = 'NONE', status = 1, ban_reason = NULL"
            + " WHERE id = #{id}")
    int restoreById(@Param("id") Long id);
}
