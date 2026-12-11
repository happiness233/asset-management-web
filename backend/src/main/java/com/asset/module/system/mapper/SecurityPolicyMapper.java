package com.asset.module.system.mapper;

import com.asset.module.system.entity.SecurityPolicy;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/** 安全策略 Mapper（单行配置，只读为主） */
@Mapper
public interface SecurityPolicyMapper extends BaseMapper<SecurityPolicy> {
}
