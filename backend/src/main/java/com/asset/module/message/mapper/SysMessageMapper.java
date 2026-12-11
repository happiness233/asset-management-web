package com.asset.module.message.mapper;

import com.asset.module.message.entity.SysMessage;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/** 系统消息 Mapper（前台用户消息域） */
@Mapper
public interface SysMessageMapper extends BaseMapper<SysMessage> {
}
