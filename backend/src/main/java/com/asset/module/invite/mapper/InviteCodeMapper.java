package com.asset.module.invite.mapper;

import com.asset.module.invite.entity.InviteCode;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 邀请码 Mapper */
@Mapper
public interface InviteCodeMapper extends BaseMapper<InviteCode> {

    /**
     * 逻辑删除并写删除时间。
     *
     * <p>为什么不直接 {@code deleteById}：{@code @TableLogic} 只会把 {@code deleted} 置 1，
     * 再想补 {@code deleted_at} 时 wrapper 更新会自动带上 {@code deleted = 0}，
     * 刚删完的记录匹配 0 行——本项目已经在资产/账号恢复上踩过两次这个坑。
     */
    @Update("UPDATE sys_invite_code SET deleted = 1, deleted_at = NOW() WHERE id = #{id} AND deleted = 0")
    int softDelete(@Param("id") Long id);
}
