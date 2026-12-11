package com.asset.module.lead.service;

import com.asset.common.api.PageData;
import com.asset.common.exception.BusinessException;
import com.asset.module.lead.dto.LeadActions;
import com.asset.module.lead.dto.LeadGroupQuery;
import com.asset.module.lead.dto.LeadGroupVO;
import com.asset.module.lead.dto.LeadQuery;
import com.asset.module.lead.dto.LeadVO;
import com.asset.module.lead.dto.SubmitLeadRequest;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.admin.service.AuditActions;
import com.asset.module.admin.service.AuditTarget;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.lead.entity.Lead;
import com.asset.module.lead.entity.LeadFollow;
import com.asset.module.lead.mapper.LeadFollowMapper;
import com.asset.module.lead.mapper.LeadMapper;
import com.asset.module.portal.entity.Asset;
import com.asset.module.portal.entity.Listing;
import com.asset.module.portal.mapper.AssetMapper;
import com.asset.module.portal.mapper.ListingMapper;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import com.asset.security.DataScopeService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 意向线索：提交、查询、跟进、成交。
 *
 * <p>这个类里最要紧的不是 CRUD，而是几条**不能被绕过的规则**：
 * <ol>
 *   <li><b>归属只认 token</b>：{@code user_id} 由登录态写入，请求体里没有这个字段；</li>
 *   <li><b>同一账号同一标的 24 小时内只能留一次</b>：否则运营会在同一套房上
 *       收到同一个人十条重复线索；</li>
 *   <li><b>成交必须两边一起改</b>：线索 → {@code DEAL}、发布 → {@code DEALT}、
 *       同标的其他进行中线索 → {@code CLOSED}。只改一边就会出现"已成交还在卖"或
 *       "线索已成交、资产还在售"的矛盾状态（docs 里的数据一致性铁律）；</li>
 *   <li><b>法拍不参与</b>：成交结果只能由法院裁定录入，法拍发布一律拒绝进入成交接口。</li>
 * </ol>
 */
@Service
public class LeadService {

    private static final Logger log = LoggerFactory.getLogger(LeadService.class);

    /** 手工可置的状态：DEAL 只能由成交接口写，CLOSED/CANCELLED 是系统/用户动作 */
    private static final Set<String> MANUAL_STATUS = Set.of("FOLLOWING", "VALID", "INVALID");
    /** 终态：不再允许改状态，但可以继续追加跟进记录 */
    private static final Set<String> TERMINAL_STATUS = Set.of("DEAL", "CLOSED", "CANCELLED");
    /** 成交时要被关闭的"进行中"线索 */
    private static final List<String> OPEN_STATUS = List.of("NEW", "FOLLOWING", "VALID");

    private static final int DEFAULT_SIZE = 9;
    private static final int MAX_SIZE = 100;
    /** 批量分配单次上限：接口不分页，一次勾太多会让事务过长 */
    private static final int MAX_BATCH_ASSIGN = 200;

    private static final DateTimeFormatter LEAD_NO_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private static final Map<String, String> CATEGORY_LABELS = Map.of(
            "RESIDENTIAL", "住宅", "SHOP", "商铺", "OFFICE", "写字楼", "FACTORY", "厂房/仓库",
            "LAND", "土地", "PARKING", "车位", "EQUITY", "股权/债权", "OTHER", "其他");

    private final LeadMapper leadMapper;
    private final LeadFollowMapper followMapper;
    private final ListingMapper listingMapper;
    private final AssetMapper assetMapper;
    private final SysUserMapper userMapper;
    private final DataScopeService dataScope;
    private final AdminOperationLogger operationLogger;

    public LeadService(LeadMapper leadMapper,
                       LeadFollowMapper followMapper,
                       ListingMapper listingMapper,
                       AssetMapper assetMapper,
                       SysUserMapper userMapper,
                       DataScopeService dataScope,
                       AdminOperationLogger operationLogger) {
        this.leadMapper = leadMapper;
        this.followMapper = followMapper;
        this.listingMapper = listingMapper;
        this.assetMapper = assetMapper;
        this.userMapper = userMapper;
        this.dataScope = dataScope;
        this.operationLogger = operationLogger;
    }

    // ------------------------------------------------------------------
    //  前台：提交意向 / 我的意向
    // ------------------------------------------------------------------

    @Transactional
    public LeadVO submit(Long userId, SubmitLeadRequest req) {
        if (userId == null) {
            throw BusinessException.unauthorized("请先登录后再提交意向");
        }
        // 已实名才能留资（docs/06 E1 P0）：意向要转给资产方跟进，
        // 一个没核实身份的"张先生"对接不动产交易，对买卖双方都没有保障。
        SysUser user = userMapper.selectById(userId);
        if (user == null) {
            throw BusinessException.unauthorized("登录状态已失效，请重新登录");
        }
        if (!"APPROVED".equals(user.getIdentityStatus())) {
            throw BusinessException.badRequest("请先在「认证中心」完成实名认证，再提交意向");
        }
        Listing listing = listingMapper.selectById(req.listingId());
        if (listing == null) {
            throw BusinessException.notFound("资产不存在或已下架");
        }
        if ("FORECLOSURE".equals(listing.getPublishType())) {
            // 法拍报名是独立实体，报名信息（保证金、资格）与购买意向完全不同
            throw BusinessException.badRequest("法拍标的请使用「报名参拍」，不走购买/承租意向");
        }
        // 锁定期的意义就是独占：此时不再接受其他人的意向，否则「先到先得」形同虚设
        if ("LOCKED".equals(listing.getStatus())) {
            throw BusinessException.badRequest("该资产已被其他用户抢先锁定，暂不接受新的意向");
        }
        if (!"PUBLISHED".equals(listing.getStatus())) {
            throw BusinessException.badRequest("该资产当前不接受意向（已成交或已下架）");
        }

        // 24 小时去重：同一人对同一标的反复提交，只会把运营的跟进列表刷成噪音
        Lead existing = leadMapper.selectOne(Wrappers.<Lead>lambdaQuery()
                .eq(Lead::getUserId, userId)
                .eq(Lead::getListingId, listing.getId())
                .ge(Lead::getCreatedAt, LocalDateTime.now().minusHours(24))
                .orderByDesc(Lead::getCreatedAt)
                .last("LIMIT 1"));
        if (existing != null) {
            throw BusinessException.badRequest(
                    "你已提交过该资产的意向（线索号 " + existing.getLeadNo() + "），请勿重复提交");
        }

        Lead lead = new Lead();
        lead.setLeadNo(nextLeadNo());
        lead.setListingId(listing.getId());
        lead.setAssetId(listing.getAssetId());
        lead.setUserId(userId);
        lead.setLeadType(req.leadType());
        lead.setContactName(req.contactName().trim());
        lead.setContactPhone(req.contactPhone().trim());
        lead.setCompany(blankToNull(req.company()));
        lead.setIntentPrice(req.intentPrice());
        lead.setRemark(blankToNull(req.remark()));
        lead.setStatus("NEW");
        lead.setSource("WEB");
        leadMapper.insert(lead);

        // 冗余统计：列表卡片要显示"有几个人问过"，不能每次都 count
        listingMapper.update(null, Wrappers.<Listing>lambdaUpdate()
                .eq(Listing::getId, listing.getId())
                .setSql("lead_count = lead_count + 1"));

        return LeadVO.from(lead, listing.getTitle(), listing.getPublishType(), List.of(), false);
    }

    /**
     * 用户取消自己的意向：只允许进行中的线索，且必须按 token 归属校验。
     * 已成交 / 已关闭 / 已取消的线索不能被用户单方面改动，否则后台统计会被抹掉。
     */
    @Transactional
    public void cancelMine(Long userId, Long leadId) {
        Lead lead = requireMine(userId, leadId);
        if (!Set.of("NEW", "FOLLOWING", "VALID").contains(lead.getStatus())) {
            throw BusinessException.badRequest("该意向当前不可取消");
        }
        leadMapper.update(null, Wrappers.<Lead>lambdaUpdate()
                .eq(Lead::getId, leadId)
                .eq(Lead::getUserId, userId)
                .set(Lead::getStatus, "CANCELLED"));
    }

    /** 用户删除自己的意向（逻辑删除，已成交不可删） */
    @Transactional
    public void deleteMine(Long userId, Long leadId) {
        Lead lead = requireMine(userId, leadId);
        if ("DEAL".equals(lead.getStatus())) {
            throw BusinessException.badRequest("已成交的意向不可删除，如需处理请联系客服");
        }
        leadMapper.update(null, Wrappers.<Lead>lambdaUpdate()
                .eq(Lead::getId, leadId)
                .eq(Lead::getUserId, userId)
                .set(Lead::getDeleted, 1));
    }

    private Lead requireMine(Long userId, Long leadId) {
        Lead lead = leadId == null ? null : leadMapper.selectById(leadId);
        if (lead == null || !java.util.Objects.equals(userId, lead.getUserId())) {
            throw BusinessException.notFound("意向不存在");
        }
        return lead;
    }

    /** 我的意向（按账号过滤，含标的标题与发布形式） */
    public List<LeadVO> myLeads(Long userId) {
        if (userId == null) throw BusinessException.unauthorized("请先登录");
        List<Lead> rows = leadMapper.selectList(Wrappers.<Lead>lambdaQuery()
                .eq(Lead::getUserId, userId)
                .orderByDesc(Lead::getCreatedAt));
        return toVOList(rows, false, false);
    }

    /** 我对某个标的提交过的意向（详情页据此把按钮改成「已提交」） */
    public LeadVO myLeadOfListing(Long userId, Long listingId) {
        if (userId == null || listingId == null) return null;
        Lead lead = leadMapper.selectOne(Wrappers.<Lead>lambdaQuery()
                .eq(Lead::getUserId, userId)
                .eq(Lead::getListingId, listingId)
                .orderByDesc(Lead::getCreatedAt)
                .last("LIMIT 1"));
        if (lead == null) return null;
        Listing listing = listingMapper.selectById(lead.getListingId());
        return LeadVO.from(lead, listing == null ? null : listing.getTitle(),
                listing == null ? null : listing.getPublishType(), List.of(), false);
    }

    // ------------------------------------------------------------------
    //  后台：标的聚合视图 / 统计
    // ------------------------------------------------------------------

    public PageData<LeadGroupVO> groups(LeadGroupQuery query) {
        int page = query.page() == null || query.page() < 1 ? 1 : query.page();
        int size = query.size() == null || query.size() < 1
                ? DEFAULT_SIZE : Math.min(query.size(), MAX_SIZE);

        // 两次聚合：一次不带筛选（得到 totalAll 等真实分布），一次带筛选（决定哪些标的出现、卡片数字）
        Map<Long, Map<String, Object>> allAgg = aggregate(query, false);
        if (allAgg.isEmpty()) return PageData.empty(page, size);
        Map<Long, Map<String, Object>> matchedAgg = aggregate(query, true);

        List<LeadGroupVO> groups = new ArrayList<>();
        for (Map.Entry<Long, Map<String, Object>> entry : matchedAgg.entrySet()) {
            Long listingId = entry.getKey();
            Map<String, Object> matched = entry.getValue();
            Map<String, Object> all = allAgg.getOrDefault(listingId, matched);
            long pending = num(matched, "pending");
            if (Boolean.TRUE.equals(query.onlyPending()) && pending == 0) continue;
            groups.add(new LeadGroupVO(
                    listingId, null, null, null, null, null, null, null, null,
                    null, false, null, null, null,
                    num(matched, "total"), num(all, "total"),
                    pending, num(matched, "following"), num(matched, "valid"), num(matched, "deal"),
                    toDateTime(matched.get("latestAt")), null));
        }
        if (groups.isEmpty()) return PageData.empty(page, size);

        String sort = query.sort() == null ? "pending" : query.sort();
        Comparator<LeadGroupVO> comparator = switch (sort) {
            case "latest" -> Comparator.comparing(LeadGroupVO::latestAt,
                    Comparator.nullsLast(Comparator.reverseOrder()));
            case "leads" -> Comparator.comparingLong(LeadGroupVO::totalAll).reversed();
            default -> Comparator.comparingLong(LeadGroupVO::pending).reversed()
                    .thenComparing(LeadGroupVO::latestAt,
                            Comparator.nullsLast(Comparator.reverseOrder()));
        };
        groups.sort(comparator);

        long total = groups.size();
        int from = Math.min((page - 1) * size, groups.size());
        int to = Math.min(from + size, groups.size());
        List<LeadGroupVO> slice = new ArrayList<>(groups.subList(from, to));

        return PageData.of(fillListingInfo(slice), total, page, size);
    }

    /**
     * 顶部数字条：口径必须与列表一致（排除已删除 + 数据范围），"今日"按服务端时区
     */
    public Map<String, Object> stats() {
        String scope = dataScope.current().existsFor("asset_id");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", countAll(scope));
        result.put("pending", countByStatus("NEW", scope));
        result.put("following", countByStatus("FOLLOWING", scope));
        result.put("valid", countByStatus("VALID", scope));
        result.put("deal", countByStatus("DEAL", scope));
        result.put("todayNew", leadMapper.countTodayNew(scope));
        result.put("groups", leadMapper.countDistinctListings(scope));
        return result;
    }

    /** 某个标的的全部线索（含跟进记录），按创建时间倒序 */
    public List<LeadVO> leadsByListing(Long listingId, boolean maskPhone) {
        if (listingId == null) return List.of();
        List<Lead> rows = leadMapper.selectList(Wrappers.<Lead>lambdaQuery()
                .eq(Lead::getListingId, listingId)
                .orderByDesc(Lead::getCreatedAt));
        // v5.33 起该页一次性渲染整张表，返回全量而不是分页
        return toVOList(rows, maskPhone, true);
    }

    /**
     * 后台线索行列表。
     *
     * <p>两种用法合在一个接口里：
     * <ul>
     *   <li>带 {@code listingId}：返回该标的**全部**线索（明细页一次性渲染，不分页）；</li>
     *   <li>不带：按条件筛选 + 分页（列表视图）。</li>
     * </ul>
     */
    public PageData<LeadVO> adminLeads(LeadQuery query) {
        int page = query.page() == null || query.page() < 1 ? 1 : query.page();
        int size = query.size() == null || query.size() < 1
                ? 10 : Math.min(query.size(), MAX_SIZE);

        LambdaQueryWrapper<Lead> wrapper = Wrappers.lambdaQuery();
        // 数据范围先收敛：带 listingId 的明细查询同样受限，否则改个 URL 就能看别的区域线索
        String scope = dataScope.current().existsFor("asset_id");
        if (scope != null) wrapper.apply(scope);
        if (query.listingId() != null) {
            wrapper.eq(Lead::getListingId, query.listingId());
            String sort = query.sort() == null ? "latest" : query.sort();
            switch (sort) {
                case "oldest" -> wrapper.orderByAsc(Lead::getCreatedAt);
                case "price" -> wrapper.orderByDesc(Lead::getIntentPrice).orderByDesc(Lead::getCreatedAt);
                default -> wrapper.orderByDesc(Lead::getCreatedAt);
            }
            List<Lead> rows = leadMapper.selectList(wrapper);
            return PageData.of(toVOList(rows, true, true), rows.size(), 1,
                    Math.max(rows.size(), 1));
        }

        if (query.status() != null && !query.status().isBlank()) {
            wrapper.eq(Lead::getStatus, query.status());
        }
        if (query.leadType() != null && !query.leadType().isBlank()) {
            wrapper.eq(Lead::getLeadType, query.leadType());
        }
        if (query.publishType() != null && !query.publishType().isBlank()) {
            List<Long> listingIds = listingMapper.selectList(Wrappers.<Listing>lambdaQuery()
                            .select(Listing::getId)
                            .eq(Listing::getPublishType, query.publishType()))
                    .stream().map(Listing::getId).toList();
            if (listingIds.isEmpty()) {
                return PageData.empty(page, size);
            }
            wrapper.in(Lead::getListingId, listingIds);
        }
        if (query.keyword() != null && !query.keyword().isBlank()) {
            String keyword = query.keyword().trim();
            List<Long> titleMatched = listingMapper.selectList(Wrappers.<Listing>lambdaQuery()
                            .select(Listing::getId)
                            .like(Listing::getTitle, keyword))
                    .stream().map(Listing::getId).toList();
            wrapper.and(x -> {
                x.like(Lead::getContactName, keyword)
                        .or().like(Lead::getContactPhone, keyword)
                        .or().like(Lead::getLeadNo, keyword)
                        .or().like(Lead::getCompany, keyword);
                if (!titleMatched.isEmpty()) {
                    x.or().in(Lead::getListingId, titleMatched);
                }
            });
        }

        Long total = leadMapper.selectCount(wrapper);
        if (total == null || total == 0) return PageData.empty(page, size);
        wrapper.orderByDesc(Lead::getCreatedAt)
                .last("LIMIT " + size + " OFFSET " + (long) (page - 1) * size);
        List<Lead> rows = leadMapper.selectList(wrapper);
        return PageData.of(toVOList(rows, true, false), total, page, size);
    }

    /** 单个标的的聚合卡片（明细页头部用） */
    public LeadGroupVO groupOf(Long listingId) {
        if (listingId == null) return null;
        List<Lead> rows = leadMapper.selectList(Wrappers.<Lead>lambdaQuery()
                .eq(Lead::getListingId, listingId));
        if (rows.isEmpty()) return null;

        long pending = rows.stream().filter(l -> "NEW".equals(l.getStatus())).count();
        long following = rows.stream().filter(l -> "FOLLOWING".equals(l.getStatus())).count();
        long valid = rows.stream().filter(l -> "VALID".equals(l.getStatus())).count();
        long deal = rows.stream().filter(l -> "DEAL".equals(l.getStatus())).count();
        LocalDateTime latestAt = rows.stream().map(Lead::getCreatedAt)
                .filter(java.util.Objects::nonNull)
                .max(LocalDateTime::compareTo).orElse(null);

        LeadGroupVO shell = new LeadGroupVO(listingId, null, null, null, null, null, null, null,
                null, null, false, null, null, null,
                rows.size(), rows.size(), pending, following, valid, deal, latestAt, null);
        return fillListingInfo(List.of(shell)).get(0);
    }

    public LeadVO detail(Long id) {
        Lead lead = require(id);
        assertLeadInScope(lead);
        Listing listing = listingMapper.selectById(lead.getListingId());
        List<LeadVO.FollowVO> follows = followsOf(List.of(id)).getOrDefault(id, List.of());
        return LeadVO.from(lead, listing == null ? null : listing.getTitle(),
                listing == null ? null : listing.getPublishType(), follows, false);
    }

    // ------------------------------------------------------------------
    //  后台：状态流转 / 跟进 / 成交
    // ------------------------------------------------------------------

    @Transactional
    public void updateStatus(Long id, String status) {
        Lead lead = require(id);
        if (!MANUAL_STATUS.contains(status)) {
            throw BusinessException.badRequest("只能把线索置为「跟进中 / 有效 / 无效」；成交请走成交操作");
        }
        if (TERMINAL_STATUS.contains(lead.getStatus())) {
            throw BusinessException.badRequest("该线索已结束，不能再变更状态（可继续追加跟进记录）");
        }
        leadMapper.update(null, Wrappers.<Lead>lambdaUpdate()
                .eq(Lead::getId, id)
                .set(Lead::getStatus, status));
        operationLogger.entry(AuthContext.get(), "线索", AuditActions.LEAD_STATUS)
                .target(AuditTarget.LEAD, leadLabel(lead))
                .detail("调整线索状态")
                .diff(statusLabel(lead.getStatus()), statusLabel(status))
                .write();
    }

    @Transactional
    public void addFollow(Long id, LeadActions.FollowRequest req, AdminPrincipal operator) {
        Lead lead = require(id);

        String statusAfter = blankToNull(req.statusAfter());
        if (statusAfter != null && !MANUAL_STATUS.contains(statusAfter)) {
            throw BusinessException.badRequest("跟进后的状态只能是「跟进中 / 有效 / 无效」");
        }

        LeadFollow follow = new LeadFollow();
        follow.setLeadId(id);
        follow.setContent(req.content().trim());
        follow.setFollowType(normalizeFollowType(req.followType()));
        follow.setNextTime(parseDateTime(req.nextTime()));
        follow.setStatusAfter(statusAfter);
        follow.setOperatorId(operator == null ? null : operator.accountId());
        follow.setOperatorName(operator == null ? null : operator.username());
        followMapper.insert(follow);

        LambdaUpdateWrapper<Lead> update = Wrappers.<Lead>lambdaUpdate()
                .eq(Lead::getId, id)
                .set(Lead::getHandledAt, LocalDateTime.now())
                .set(Lead::getHandlerId, operator == null ? null : operator.accountId())
                .set(Lead::getHandlerName, handlerNameOf(operator));
        if (statusAfter != null && !TERMINAL_STATUS.contains(lead.getStatus())) {
            update.set(Lead::getStatus, statusAfter);
        }
        leadMapper.update(null, update);
        String afterStatus = statusAfter != null && !TERMINAL_STATUS.contains(lead.getStatus())
                ? statusAfter : lead.getStatus();
        operationLogger.entry(operator, "线索", AuditActions.LEAD_FOLLOW)
                .target(AuditTarget.LEAD, leadLabel(lead))
                .detail("跟进记录：" + trimTo(req.content().trim(), 80))
                .diff(statusLabel(lead.getStatus()), statusLabel(afterStatus))
                .write();
    }

    /**
     * 标记成交。
     *
     * <p>四件事必须在**同一个事务**里：线索置 DEAL、发布置 DEALT、写成交时间与备注、
     * 同标的其他进行中线索置 CLOSED。少做一步就会出现矛盾状态：
     * 只改线索 → 资产还在大厅继续收意向；只改发布 → 那条线索还是"跟进中"，
     * 运营第二天会再去跟进一个已经成交的客户。
     */
    @Transactional
    public void deal(Long leadId, String remark, AdminPrincipal operator) {
        Lead lead = require(leadId);
        if ("DEAL".equals(lead.getStatus())) {
            throw BusinessException.badRequest("该线索已成交");
        }
        Listing listing = listingMapper.selectById(lead.getListingId());
        if (listing == null) {
            throw BusinessException.notFound("关联资产不存在");
        }
        if ("FORECLOSURE".equals(listing.getPublishType())) {
            throw BusinessException.badRequest("法拍标的由法院裁定成交，平台不提供锁定/标记成交");
        }
        if ("DEALT".equals(listing.getStatus())) {
            throw BusinessException.badRequest("该资产已是成交状态");
        }

        LocalDateTime now = LocalDateTime.now();
        listingMapper.update(null, Wrappers.<Listing>lambdaUpdate()
                .eq(Listing::getId, listing.getId())
                .set(Listing::getStatus, "DEALT")
                .set(Listing::getDealtAt, now)
                .set(Listing::getDealSource, "ADMIN")
                .set(Listing::getDealRemark, blankToNull(remark)));

        leadMapper.update(null, Wrappers.<Lead>lambdaUpdate()
                .eq(Lead::getId, leadId)
                .set(Lead::getStatus, "DEAL")
                .set(Lead::getHandledAt, now)
                .set(Lead::getHandlerId, operator == null ? null : operator.accountId())
                .set(Lead::getHandlerName, handlerNameOf(operator)));

        int closed = leadMapper.update(null, Wrappers.<Lead>lambdaUpdate()
                .eq(Lead::getListingId, listing.getId())
                .ne(Lead::getId, leadId)
                .in(Lead::getStatus, OPEN_STATUS)
                .set(Lead::getStatus, "CLOSED"));
        log.info("线索 {} 成交：发布 {} 置 DEALT，关闭同标的其他线索 {} 条",
                lead.getLeadNo(), listing.getId(), closed);
        operationLogger.entry(operator, "线索", AuditActions.DEAL_LEAD)
                .target(AuditTarget.LEAD, leadLabel(lead))
                .detail("标记成交" + (closed > 0 ? "，同标的其他进行中线索关闭 " + closed + " 条" : "")
                        + (remark == null || remark.isBlank() ? "" : "；备注：" + trimTo(remark.trim(), 60)))
                .diff(statusLabel(lead.getStatus()), "已成交（资产同步置为已成交）")
                .write();
    }

    // ------------------------------------------------------------------
    //  后台：删除 / 批量操作
    // ------------------------------------------------------------------

    @Transactional
    public void delete(Long id) {
        Lead lead = require(id);
        leadMapper.deleteById(id);
        operationLogger.entry(AuthContext.get(), "线索", AuditActions.DELETE_LEAD)
                .target(AuditTarget.LEAD, leadLabel(lead))
                .detail("删除线索（逻辑删除，跟进记录保留可追溯）")
                .diff(statusLabel(lead.getStatus()), "已删除")
                .write();
    }

    @Transactional
    public void batchDelete(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        List<Lead> rows = leadMapper.selectBatchIds(ids);
        List<String> names = rows.stream().map(this::leadLabel).toList();
        // 用条件删除而不是 deleteByIds：后者在部分 MyBatis-Plus 版本里不存在，
        // 且走 wrapper 能确保逻辑删除字段由 @TableLogic 统一处理
        leadMapper.delete(Wrappers.<Lead>lambdaQuery().in(Lead::getId, ids));
        operationLogger.entry(AuthContext.get(), "线索", AuditActions.DELETE_LEAD)
                .target(AuditTarget.LEAD, rows.isEmpty() ? ids.size() + " 条线索" : AdminOperationLogger.joinNames(names, 60))
                .detail("批量删除线索 " + rows.size() + " 条")
                .diff("存在", "已删除")
                .write();
    }

    /**
     * 批量分配跟进人。
     *
     * <p>三条约束：
     * <ol>
     *   <li>跟进人必须是**启用中的管理员**：分配给一个不存在或已停用的账号等于没分，
     *       线索会永远停在"待分配"却没人知道为什么；</li>
     *   <li>单次上限 200 条：批量接口没有分页，一次勾几千条会让事务过长；</li>
     *   <li>分配同时把 {@code NEW} 推进到 {@code FOLLOWING}——已经指派了人还叫"未处理"
     *       与线索列表的筛选口径矛盾。</li>
     * </ol>
     */
    @Transactional
    public int batchAssign(List<Long> ids, Long handlerId, AdminPrincipal actor) {
        if (ids == null || ids.isEmpty()) throw BusinessException.badRequest("请先选择线索");
        if (handlerId == null) throw BusinessException.badRequest("请选择跟进人");
        if (ids.size() > MAX_BATCH_ASSIGN) {
            throw BusinessException.badRequest("单次最多分配 " + MAX_BATCH_ASSIGN + " 条，请分批操作");
        }
        SysUser handler = userMapper.selectById(handlerId);
        if (handler == null || !"ADMIN".equals(handler.getRole())
                || handler.getStatus() == null || handler.getStatus() != 1) {
            throw BusinessException.badRequest("跟进人不存在或已停用");
        }
        String name = handler.getNickname() == null || handler.getNickname().isBlank()
                ? handler.getUsername() : handler.getNickname();
        List<Long> unique = ids.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (unique.isEmpty()) throw BusinessException.badRequest("请先选择线索");

        int changed = leadMapper.update(null, Wrappers.<Lead>lambdaUpdate()
                .in(Lead::getId, unique)
                .set(Lead::getHandlerId, handlerId)
                .set(Lead::getHandlerName, name)
                // NEW → FOLLOWING 只能走 SQL 表达式：wrapper 的 set 是常量，无法按当前值分支
                .setSql("status = CASE WHEN status = 'NEW' THEN 'FOLLOWING' ELSE status END"));
        log.info("批量分配线索 {} 条给 {}（{}）", changed, name, handlerId);
        operationLogger.entry(actor, "线索", AuditActions.BATCH_LEAD)
                .target(AuditTarget.LEAD, unique.size() + " 条线索")
                .detail("批量分配给 " + name + "（" + handler.getUsername() + "），实际更新 " + changed + " 条")
                .diff("跟进人：未分配（或原跟进人）", "跟进人：" + name)
                .write();
        return changed;
    }

    /** 线索在日志里的展示名：线索号 + 联系人，够定位又不会太长 */
    private String leadLabel(Lead lead) {
        if (lead == null) return "线索";
        String no = lead.getLeadNo() == null ? "线索 " + lead.getId() : lead.getLeadNo();
        return lead.getContactName() == null || lead.getContactName().isBlank()
                ? no : no + "（" + lead.getContactName() + "）";
    }

    /**
     * 状态码转成人话。
     *
     * <p>审计的「操作前后」是给运营和监管看的，不是给程序看的：
     * 存 `NEW → FOLLOWING` 等于让人去翻代码，存「待处理 → 跟进中」才叫留痕。
     */
    private String statusLabel(String status) {
        if (status == null) return "未知";
        return switch (status) {
            case "NEW" -> "待处理";
            case "FOLLOWING" -> "跟进中";
            case "VALID" -> "有效";
            case "INVALID" -> "无效";
            case "DEAL" -> "已成交";
            case "CLOSED" -> "已关闭";
            case "CANCELLED" -> "已取消";
            default -> status;
        };
    }

    private String trimTo(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    /** 当前操作人的展示名（优先昵称，没有就退回账号名） */
    private String handlerNameOf(AdminPrincipal operator) {
        if (operator == null || operator.accountId() == null) return null;
        SysUser user = userMapper.selectById(operator.accountId());
        if (user == null) return operator.username();
        return user.getNickname() == null || user.getNickname().isBlank()
                ? user.getUsername() : user.getNickname();
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    /**
     * 单条详情也必须与列表同口径收敛。
     *
     * <p>列表 / 聚合 / 统计都拼了 {@code scopeRegions} 的 EXISTS，只有详情是「按 id 直查」；
     * 而详情恰恰返回完整手机号——不补这一刀，受限区域管理员猜个 id 就能看到别区域的客户电话。
     * 越界时返回「线索不存在」而不是 403，不暴露对象是否存在。
     */
    private void assertLeadInScope(Lead lead) {
        DataScopeService.RegionScope scope = dataScope.current();
        if (!scope.restricted()) return;
        Asset asset = lead.getAssetId() == null ? null : assetMapper.selectById(lead.getAssetId());
        if (asset == null || !scope.contains(asset.getRegion())) {
            throw BusinessException.notFound("线索不存在");
        }
    }

    private Lead require(Long id) {
        Lead lead = id == null ? null : leadMapper.selectById(id);
        if (lead == null) throw BusinessException.notFound("线索不存在");
        return lead;
    }

    private long countByStatus(String status, String scope) {
        LambdaQueryWrapper<Lead> wrapper = Wrappers.<Lead>lambdaQuery().eq(Lead::getStatus, status);
        if (scope != null) wrapper.apply(scope);
        return leadMapper.selectCount(wrapper);
    }

    private long countAll(String scope) {
        LambdaQueryWrapper<Lead> wrapper = Wrappers.lambdaQuery();
        if (scope != null) wrapper.apply(scope);
        return leadMapper.selectCount(wrapper);
    }

    /**
     * 一次聚合查询得到每个标的的线索分布。
     *
     * <p>用 SQL 聚合而不是把线索全查进内存：线索是增长最快的表，
     * 一旦上万条，"查全部再分组"会把这个接口拖成最慢的一个。
     */
    private Map<Long, Map<String, Object>> aggregate(LeadGroupQuery query, boolean applyFilters) {
        // 这里用 QueryWrapper 而不是 LambdaQueryWrapper：聚合列、别名和 GROUP BY 都是字符串，
        // lambda 版本没有 select(String...) 重载
        QueryWrapper<Lead> wrapper = new QueryWrapper<>();
        wrapper.select("listing_id AS listingId",
                        "COUNT(*) AS total",
                        "SUM(status = 'NEW') AS pending",
                        "SUM(status = 'FOLLOWING') AS following",
                        "SUM(status = 'VALID') AS valid",
                        "SUM(status = 'DEAL') AS deal",
                        "MAX(created_at) AS latestAt")
                .groupBy("listing_id");
        if (applyFilters) {
            applyFilters(wrapper, query);
        }
        Map<Long, Map<String, Object>> result = new LinkedHashMap<>();
        for (Map<String, Object> row : leadMapper.selectMaps(wrapper)) {
            Object listingId = row.get("listingId");
            if (listingId == null) continue;
            result.put(Long.valueOf(listingId.toString()), row);
        }
        return result;
    }

    private void applyFilters(QueryWrapper<Lead> wrapper, LeadGroupQuery query) {
        // 数据范围：聚合视图与列表必须同一口径，否则卡片数字和点进去的明细对不上
        String scope = dataScope.current().existsFor("asset_id");
        if (scope != null) wrapper.apply(scope);
        if (query.status() != null && !query.status().isBlank()) {
            wrapper.eq("status", query.status());
        }
        if (query.leadType() != null && !query.leadType().isBlank()) {
            wrapper.eq("lead_type", query.leadType());
        }
        // 发布形式不是 lead 的字段：先按 listing 反查出 ID 再收敛
        if (query.publishType() != null && !query.publishType().isBlank()) {
            List<Long> listingIds = listingMapper.selectList(Wrappers.<Listing>lambdaQuery()
                            .select(Listing::getId)
                            .eq(Listing::getPublishType, query.publishType()))
                    .stream().map(Listing::getId).toList();
            if (listingIds.isEmpty()) {
                wrapper.apply("1 = 0");
            } else {
                wrapper.in("listing_id", listingIds);
            }
        }
        if (query.keyword() != null && !query.keyword().isBlank()) {
            String keyword = query.keyword().trim();
            List<Long> titleMatched = listingMapper.selectList(Wrappers.<Listing>lambdaQuery()
                            .select(Listing::getId)
                            .like(Listing::getTitle, keyword))
                    .stream().map(Listing::getId).toList();
            wrapper.and(x -> {
                x.like("contact_name", keyword)
                        .or().like("contact_phone", keyword)
                        .or().like("lead_no", keyword)
                        .or().like("company", keyword);
                if (!titleMatched.isEmpty()) {
                    x.or().in("listing_id", titleMatched);
                }
            });
        }
    }

    /** 给分页后的卡片补上标的与资产信息（只查这一页，避免整表加载） */
    private List<LeadGroupVO> fillListingInfo(List<LeadGroupVO> groups) {
        if (groups.isEmpty()) return groups;
        List<Long> ids = groups.stream().map(LeadGroupVO::listingId).toList();

        Map<Long, Listing> listingMap = new HashMap<>();
        for (Listing listing : listingMapper.selectByIdsIncludingDeleted(ids)) {
            listingMap.put(listing.getId(), listing);
        }
        List<Long> assetIds = listingMap.values().stream()
                .map(Listing::getAssetId).filter(java.util.Objects::nonNull).distinct().toList();
        Map<Long, Asset> assetMap = new HashMap<>();
        if (!assetIds.isEmpty()) {
            for (Asset asset : assetMapper.selectBatchIds(assetIds)) {
                assetMap.put(asset.getId(), asset);
            }
        }
        Map<Long, Lead> latestMap = latestLeads(ids);

        List<LeadGroupVO> result = new ArrayList<>(groups.size());
        for (LeadGroupVO g : groups) {
            Listing listing = listingMap.get(g.listingId());
            Asset asset = listing == null ? null : assetMap.get(listing.getAssetId());
            Lead latest = latestMap.get(g.listingId());
            LeadVO latestVO = latest == null ? null : LeadVO.from(latest,
                    listing == null ? null : listing.getTitle(),
                    listing == null ? null : listing.getPublishType(), List.of(), true);
            result.add(new LeadGroupVO(
                    g.listingId(),
                    listing == null ? "标的 #" + g.listingId() : listing.getTitle(),
                    listing == null ? null : listing.getPublishType(),
                    asset == null ? null : asset.getCoverUrl(),
                    asset == null ? null : CATEGORY_LABELS.get(asset.getCategory()),
                    asset == null ? null : asset.getArea(),
                    asset == null ? null : asset.getRegionPath(),
                    asset == null ? null : asset.getAddress(),
                    priceText(listing),
                    listing == null ? null : listing.getStatus(),
                    listing == null,
                    listing == null ? null : listing.getDealtAt(),
                    listing == null ? null : listing.getDealRemark(),
                    ownerName(listing),
                    g.total(), g.totalAll(), g.pending(), g.following(), g.valid(), g.deal(),
                    latest == null ? g.latestAt() : latest.getCreatedAt(),
                    latestVO));
        }
        return result;
    }

    /** 这一页每个标的最新一条线索：一次 IN 查询后在内存里取首条 */
    private Map<Long, Lead> latestLeads(List<Long> listingIds) {
        List<Lead> rows = leadMapper.selectList(Wrappers.<Lead>lambdaQuery()
                .in(Lead::getListingId, listingIds)
                .orderByDesc(Lead::getCreatedAt));
        Map<Long, Lead> result = new LinkedHashMap<>();
        for (Lead lead : rows) {
            result.putIfAbsent(lead.getListingId(), lead);
        }
        return result;
    }

    private List<LeadVO> toVOList(List<Lead> rows, boolean maskPhone, boolean withFollows) {
        if (rows.isEmpty()) return List.of();
        List<Long> ids = rows.stream().map(Lead::getId).toList();
        Map<Long, List<LeadVO.FollowVO>> followMap = withFollows ? followsOf(ids) : Map.of();
        Map<Long, Listing> listingMap = new HashMap<>();
        List<Long> listingIds = rows.stream().map(Lead::getListingId).distinct().toList();
        if (!listingIds.isEmpty()) {
            for (Listing listing : listingMapper.selectByIdsIncludingDeleted(listingIds)) {
                listingMap.put(listing.getId(), listing);
            }
        }
        List<LeadVO> result = new ArrayList<>(rows.size());
        for (Lead lead : rows) {
            Listing listing = listingMap.get(lead.getListingId());
            result.add(LeadVO.from(lead,
                    listing == null ? "标的 #" + lead.getListingId() : listing.getTitle(),
                    listing == null ? null : listing.getPublishType(),
                    followMap.getOrDefault(lead.getId(), List.of()),
                    maskPhone));
        }
        return result;
    }

    private Map<Long, List<LeadVO.FollowVO>> followsOf(List<Long> leadIds) {
        if (leadIds.isEmpty()) return Map.of();
        List<LeadFollow> rows = followMapper.selectList(Wrappers.<LeadFollow>lambdaQuery()
                .in(LeadFollow::getLeadId, leadIds)
                .orderByDesc(LeadFollow::getCreatedAt));
        Map<Long, List<LeadVO.FollowVO>> result = new LinkedHashMap<>();
        for (LeadFollow row : rows) {
            result.computeIfAbsent(row.getLeadId(), k -> new ArrayList<>())
                    .add(new LeadVO.FollowVO(row.getContent(), row.getFollowType(),
                            row.getOperatorName(), row.getCreatedAt()));
        }
        return result;
    }

    private String priceText(Listing listing) {
        if (listing == null) return null;
        BigDecimal value = switch (listing.getPublishType() == null ? "" : listing.getPublishType()) {
            case "INVEST" -> listing.getRentPrice() != null ? listing.getRentPrice() : listing.getPrice();
            case "FORECLOSURE" -> listing.getStartPrice();
            default -> listing.getPrice();
        };
        if (value == null) return "面议";
        if (listing.getNegotiable() != null && listing.getNegotiable() == 1) return "面议";
        String unit = switch (listing.getPublishType() == null ? "" : listing.getPublishType()) {
            case "INVEST" -> " 元/㎡/月";
            case "FORECLOSURE" -> " 万元起拍";
            default -> " 万元";
        };
        return value.stripTrailingZeros().toPlainString() + unit;
    }

    private String ownerName(Listing listing) {
        if (listing == null) return null;
        if (listing.getOwnerAccountId() == null || listing.getOwnerAccountId() == 1L) return "平台运营";
        if ("CONSIGNMENT".equals(listing.getPublishSource())) return "个人委托";
        return "企业发布";
    }

    private String nextLeadNo() {
        return "LD" + LocalDateTime.now().format(LEAD_NO_TIME)
                + String.format("%03d", (int) (Math.random() * 1000));
    }

    private static long num(Map<String, Object> row, String key) {
        Object value = row.get(key);
        if (value == null) return 0;
        return value instanceof Number number ? number.longValue()
                : Long.parseLong(value.toString());
    }

    private static LocalDateTime toDateTime(Object value) {
        if (value instanceof LocalDateTime dateTime) return dateTime;
        if (value instanceof java.sql.Timestamp timestamp) return timestamp.toLocalDateTime();
        return null;
    }

    private static LocalDateTime parseDateTime(String text) {
        if (text == null || text.isBlank()) return null;
        String value = text.trim();
        try {
            if (value.length() <= 10) {
                return java.time.LocalDate.parse(value).atStartOfDay();
            }
            return LocalDateTime.parse(value,
                    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        } catch (Exception e) {
            throw BusinessException.badRequest("时间格式不正确，应为 yyyy-MM-dd HH:mm:ss");
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 跟进方式统一存英文码（PHONE / WECHAT / VISIT / OTHER），中文只在界面上出现。
     *
     * <p>历史上客户端直接传过「电话」这种中文，库里于是同时存在两种写法，
     * 表格里就会冒出 PHONE 这种英文。这里两种都收、一律落码；
     * 认不出来的落 OTHER，不把脏字符串写进库。
     */
    private static String normalizeFollowType(String raw) {
        String value = blankToNull(raw);
        if (value == null) return "PHONE";
        switch (value.toUpperCase(Locale.ROOT)) {
            case "PHONE", "电话" -> {
                return "PHONE";
            }
            case "WECHAT", "微信" -> {
                return "WECHAT";
            }
            case "VISIT", "到访" -> {
                return "VISIT";
            }
            case "OTHER", "其他" -> {
                return "OTHER";
            }
            default -> {
                return "OTHER";
            }
        }
    }
}
