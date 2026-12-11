package com.asset.module.admin.service;

import com.asset.module.lead.dto.LeadVO;
import com.asset.module.lead.entity.Lead;
import com.asset.security.DataScopeService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作台统计。
 *
 * <p>用 JdbcTemplate 而不是拼一堆 Mapper：这里是十来个互不相关的计数，
 * 走实体反而要为每个口径建查询、还要小心 {@code @TableLogic} 自动补
 * {@code deleted=0}（回收站口径恰恰要统计已删除的，被自动补条件就永远为 0）。
 *
 * <p><b>口径必须与各列表页一致</b>，否则会出现「工作台说 8 条待审、点进去只有 3 条」：
 * <ul>
 *   <li>线索一律排除逻辑删除；法拍报名不进 {@code lead}，单独统计 {@code auction_signup}；</li>
 *   <li>资产在售只算 {@code PUBLISHED}，待审只算 {@code PENDING_REVIEW}；</li>
 *   <li>待实名 / 待资质 / 待解封 / 待注销都只算未删除的账号。</li>
 * </ul>
 */
@Service
public class DashboardService {

    private final JdbcTemplate jdbc;
    private final DataScopeService dataScope;

    public DashboardService(JdbcTemplate jdbc, DataScopeService dataScope) {
        this.jdbc = jdbc;
        this.dataScope = dataScope;
    }

    public Map<String, Object> overview() {
        Map<String, Object> data = new LinkedHashMap<>();
        // 数据范围：资产 / 线索 / 法拍报名按区域收敛；账号类统计没有区域维度，保持全局
        DataScopeService.RegionScope region = dataScope.current();
        String scopeSql = region.restricted() ? " AND " + region.existsFor("asset_id") : "";
        // 最近线索是 lead JOIN listing，两张表都有 asset_id，必须带别名，否则报 ambiguous
        String leadScopeSql = region.restricted() ? " AND " + region.existsFor("l.asset_id") : "";

        // ---- 资产与发布 ----
        data.put("assetOnline", countListing("status = 'PUBLISHED'", scopeSql));
        data.put("assetDraft", countListing("status = 'DRAFT'", scopeSql));
        data.put("assetPendingReview", countListing("status = 'PENDING_REVIEW'", scopeSql));
        data.put("assetTotal", countListing("1 = 1", scopeSql));
        data.put("assetDeleted", count("SELECT COUNT(*) FROM listing WHERE deleted = 1" + scopeSql));
        data.put("totalArea", round(jdbc.queryForObject(
                "SELECT COALESCE(SUM(a.area), 0) FROM listing l JOIN asset a ON a.id = l.asset_id"
                        + " WHERE l.deleted = 0 AND l.status = 'PUBLISHED' AND a.deleted = 0",
                BigDecimal.class)));

        // ---- 账号 ----
        data.put("userPendingVerify", count(
                "SELECT COUNT(*) FROM sys_user WHERE deleted = 0 AND role <> 'ADMIN'"
                        + " AND user_type <> 'ENTERPRISE' AND identity_status = 'PENDING'"));
        data.put("entPendingVerify", count(
                "SELECT COUNT(*) FROM sys_user WHERE deleted = 0 AND user_type = 'ENTERPRISE'"
                        + " AND enterprise_status = 'PENDING'"));
        data.put("bannedCount", count("SELECT COUNT(*) FROM sys_user WHERE deleted = 0 AND status = 0"));
        data.put("unbanPendingCount", count(
                "SELECT COUNT(*) FROM sys_user WHERE deleted = 0 AND unban_status = 'PENDING'"));
        data.put("cancelPendingCount", count(
                "SELECT COUNT(*) FROM sys_user WHERE deleted = 0 AND cancel_status = 'PENDING'"));

        // ---- 线索 ----
        long leadTotal = count("SELECT COUNT(*) FROM `lead` WHERE deleted = 0" + scopeSql);
        long leadDeal = countStatus("DEAL", scopeSql);
        data.put("leadTotal", leadTotal);
        data.put("leadNew", countStatus("NEW", scopeSql));
        data.put("leadFollowing", countStatus("FOLLOWING", scopeSql));
        data.put("leadValid", countStatus("VALID", scopeSql));
        data.put("leadDeal", leadDeal);
        data.put("leadInvalid", countStatus("INVALID", scopeSql));
        data.put("convertRate", leadTotal == 0 ? 0
                : Math.round(leadDeal * 1000.0 / leadTotal) / 10.0);

        // 法拍报名独立统计：报名不写 lead，混进线索会让转化率失真
        data.put("auctionSignup", count(
                "SELECT COUNT(*) FROM auction_signup WHERE deleted = 0" + scopeSql));

        // ---- 最近线索（工作台列表，手机号脱敏） ----
        data.put("recentLeads", recentLeads(6, leadScopeSql));
        return data;
    }

    /** 资产与发布：排除回收站 */
    private long countListing(String where, String scopeSql) {
        return count("SELECT COUNT(*) FROM listing WHERE deleted = 0 AND " + where + scopeSql);
    }

    private long countStatus(String status, String scopeSql) {
        Long value = jdbc.queryForObject(
                "SELECT COUNT(*) FROM `lead` WHERE deleted = 0 AND status = ?" + scopeSql,
                Long.class, status);
        return value == null ? 0 : value;
    }

    private long count(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0 : value;
    }

    private static double round(BigDecimal value) {
        return value == null ? 0 : Math.round(value.doubleValue() * 10) / 10.0;
    }

    /**
     * 最近线索。
     *
     * <p>手机号必须脱敏后再出网：工作台是一屏概览，没有理由展示完整号码
     * （详情页才有，且每次查看留审计）。
     */
    private List<LeadVO> recentLeads(int limit, String scopeSql) {
        List<LeadVO> result = new ArrayList<>();
        jdbc.query(
                "SELECT l.*, x.title AS listing_title, x.publish_type AS listing_publish_type"
                        + " FROM `lead` l LEFT JOIN listing x ON x.id = l.listing_id"
                        + " WHERE l.deleted = 0" + scopeSql
                        + " ORDER BY l.created_at DESC, l.id DESC LIMIT " + limit,
                rs -> {
                    Lead lead = new Lead();
                    lead.setId(rs.getLong("id"));
                    lead.setLeadNo(rs.getString("lead_no"));
                    Object userId = rs.getObject("user_id");
                    lead.setUserId(userId == null ? null : ((Number) userId).longValue());
                    lead.setListingId(rs.getLong("listing_id"));
                    lead.setLeadType(rs.getString("lead_type"));
                    lead.setContactName(rs.getString("contact_name"));
                    lead.setContactPhone(rs.getString("contact_phone"));
                    lead.setCompany(rs.getString("company"));
                    lead.setStatus(rs.getString("status"));
                    if (rs.getTimestamp("created_at") != null) {
                        lead.setCreatedAt(rs.getTimestamp("created_at").toLocalDateTime());
                    }
                    result.add(LeadVO.from(lead,
                            rs.getString("listing_title"),
                            rs.getString("listing_publish_type"),
                            List.of(), true));
                });
        return result;
    }
}
