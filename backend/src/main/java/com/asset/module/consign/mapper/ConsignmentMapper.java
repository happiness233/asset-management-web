package com.asset.module.consign.mapper;

import com.asset.module.consign.entity.Consignment;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface ConsignmentMapper extends BaseMapper<Consignment> {

    /** 撤回超过 3 天且未再提交的委托（惰性清理用） */
    @Select("SELECT * FROM asset_consignment WHERE deleted = 0 AND status = 'WITHDRAWN'"
            + " AND withdrawn_at IS NOT NULL AND withdrawn_at < DATE_SUB(NOW(), INTERVAL 3 DAY)")
    List<Consignment> selectExpiredWithdrawn();

    /** 单条查询（含已删除），后台核验时用 */
    @Select("SELECT * FROM asset_consignment WHERE id = #{id} LIMIT 1")
    Consignment selectByIdIncludingDeleted(@Param("id") Long id);
}
