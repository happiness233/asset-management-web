package com.asset.module.usercenter.mapper;

import com.asset.module.usercenter.entity.Favorite;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/** 我的关注 */
@Mapper
public interface FavoriteMapper extends BaseMapper<Favorite> {
}
