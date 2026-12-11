package com.asset.module.system.mapper;

import com.asset.module.system.entity.SensitiveApproval;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/** 敏感操作复核单 Mapper */
@Mapper
public interface SensitiveApprovalMapper extends BaseMapper<SensitiveApproval> {
}
