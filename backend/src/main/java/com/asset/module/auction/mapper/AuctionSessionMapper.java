package com.asset.module.auction.mapper;

import com.asset.module.auction.entity.AuctionSession;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AuctionSessionMapper extends BaseMapper<AuctionSession> {

    /** 含已软删场次（绕过 @TableLogic）：判断 listing 是否曾建过场次，避免删除后被自动补建 */
    @org.apache.ibatis.annotations.Select("SELECT DISTINCT listing_id FROM auction_session")
    java.util.List<Long> selectAllListingIds();
}
