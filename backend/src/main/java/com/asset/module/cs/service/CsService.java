package com.asset.module.cs.service;

import com.asset.common.api.PageData;
import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.admin.service.AuditActions;
import com.asset.module.admin.service.AuditTarget;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.cs.dto.CsDtos;
import com.asset.module.cs.entity.CsTicket;
import com.asset.module.cs.entity.CsTicketMessage;
import com.asset.module.cs.mapper.CsTicketMapper;
import com.asset.module.cs.mapper.CsTicketMessageMapper;
import com.asset.module.message.entity.SysMessage;
import com.asset.module.message.mapper.SysMessageMapper;
import com.asset.module.notice.service.AdminNoticeService;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import com.asset.security.DataScopeService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 客服工单：用户提交咨询、坐席认领回复、站内信回流。
 *
 * <p>三条不能让步的规则：
 * <ol>
 *   <li><b>归属只认 token</b>：用户查 / 回 / 关都先校验 {@code ticket.user_id == 当前账号}；</li>
 *   <li><b>内部备注不外泄</b>：{@code internal_only=1} 的消息只在管理端详情出现，用户详情强制过滤；</li>
 *   <li><b>状态可追溯</b>：认领、回复、关闭都写审计，不在正文里偷偷改状态。</li>
 * </ol>
 *
 * <p>SSE 只推「有更新」的元数据（v5.83），正文始终回 REST 详情读取；
 * 内部备注只通知坐席，用户端详情接口强制过滤。
 */
@Service
public class CsService {

    private static final Logger log = LoggerFactory.getLogger(CsService.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd");

    private static final Set<String> CATEGORIES = Set.of(
            "ASSET", "QUALIFICATION", "AUCTION", "CONSIGN", "OTHER");
    private static final Set<String> STATUSES = Set.of("NEW", "FOLLOWING", "RESOLVED", "CLOSED");

    private final CsTicketMapper ticketMapper;
    private final CsTicketMessageMapper messageMapper;
    private final SysUserMapper userMapper;
    private final SysMessageMapper sysMessageMapper;
    private final AdminNoticeService noticeService;
    private final AdminOperationLogger operationLogger;
    private final DataScopeService dataScope;
    private final CsSseService sse;
    private final int slaHours;

    public CsService(CsTicketMapper ticketMapper,
                     CsTicketMessageMapper messageMapper,
                     SysUserMapper userMapper,
                     SysMessageMapper sysMessageMapper,
                     AdminNoticeService noticeService,
                             AdminOperationLogger operationLogger,
                             DataScopeService dataScope,
                             CsSseService sse,
                             @Value("${app.cs.sla-hours:24}") int slaHours) {
        this.ticketMapper = ticketMapper;
        this.messageMapper = messageMapper;
        this.userMapper = userMapper;
        this.sysMessageMapper = sysMessageMapper;
        this.noticeService = noticeService;
        this.operationLogger = operationLogger;
        this.dataScope = dataScope;
        this.sse = sse;
        this.slaHours = Math.max(1, slaHours);
    }

    // ------------------------------------------------------------------
    //  用户端
    // ------------------------------------------------------------------

    /** 用户发起咨询：工单 + 第一条消息同事务写入 */
    @Transactional
    public Long create(Long userId, CsDtos.CreateRequest req) {
        if (req == null || !notBlank(req.subject()) || !notBlank(req.content())) {
            throw BusinessException.badRequest("请填写咨询标题和内容");
        }
        String category = req.category() == null || req.category().isBlank()
                ? "OTHER" : req.category().trim().toUpperCase();
        if (!CATEGORIES.contains(category)) {
            throw BusinessException.badRequest("咨询分类不正确");
        }
        SysUser user = userMapper.selectById(userId);
        if (user == null) throw BusinessException.unauthorized("请先登录");

        CsTicket ticket = new CsTicket();
        ticket.setTicketNo(nextTicketNo());
        ticket.setUserId(userId);
        ticket.setUserName(nickname(user));
        ticket.setCategory(category);
        ticket.setSubject(trimTo(req.subject(), 200));
        ticket.setStatus("NEW");
        ticket.setListingId(req.listingId());
        ticket.setSessionId(req.sessionId());
        ticket.setPriority("NORMAL");
        ticket.setSlaDueAt(LocalDateTime.now().plusHours(slaHours));
        ticket.setUnreadUser(0);
        ticket.setUnreadAdmin(1);
        LocalDateTime now = LocalDateTime.now();
        ticket.setCreatedAt(now);
        ticket.setUpdatedAt(now);
        ticket.setLastMessageAt(now);
        ticketMapper.insert(ticket);

        append(ticket.getId(), "USER", userId, nickname(user), req.content().trim(), false, now);

        // 系统事件由服务端在事务内写，前端不直接推协同消息
        noticeService.push("CS", "有新的客服咨询",
                "【" + categoryLabel(category) + "】" + ticket.getSubject(),
                "/admin/cs", "ALL");
        Long newTicketId = ticket.getId();
        sse.publishAfterCommit(() -> sse.notifyAdmins(CsSseService.CsEvent.of(
                CsSseService.NEW_TICKET, newTicketId)));
        log.info("用户 {} 提交客服工单 {}（{}）", userId, ticket.getTicketNo(), category);
        return ticket.getId();
    }

    /** 我的工单列表 */
    public PageData<CsDtos.TicketVO> listMine(Long userId, String status, Integer page, Integer size) {
        LambdaQueryWrapper<CsTicket> q = Wrappers.<CsTicket>lambdaQuery()
                .eq(CsTicket::getUserId, userId);
        if (status != null && !status.isBlank() && STATUSES.contains(status.trim())) {
            q.eq(CsTicket::getStatus, status.trim());
        }
        q.orderByDesc(CsTicket::getLastMessageAt);
        return pageOf(q, page, size, false);
    }

    /** 我的工单详情：按归属校验，内部备注强制过滤，并把坐席消息标记为已读 */
    @Transactional
    public CsDtos.DetailVO detailMine(Long userId, Long id) {
        CsTicket ticket = mine(userId, id);
        LambdaUpdateWrapper<CsTicketMessage> read = Wrappers.<CsTicketMessage>lambdaUpdate()
                .eq(CsTicketMessage::getTicketId, id)
                .eq(CsTicketMessage::getSenderType, "ADMIN")
                .isNull(CsTicketMessage::getReadAt)
                .set(CsTicketMessage::getReadAt, LocalDateTime.now());
        messageMapper.update(null, read);
        ticketMapper.update(null, Wrappers.<CsTicket>lambdaUpdate()
                .eq(CsTicket::getId, id).set(CsTicket::getUnreadUser, 0));
        ticket.setUnreadUser(0);
        return new CsDtos.DetailVO(toVO(ticket), messagesOf(id, false));
    }

    /** 用户追加回复 */
    @Transactional
    public void replyMine(Long userId, Long id, String content) {
        CsTicket ticket = mine(userId, id);
        if ("CLOSED".equals(ticket.getStatus())) {
            throw BusinessException.badRequest("该咨询已关闭，如需继续请重新发起");
        }
        if (!notBlank(content)) throw BusinessException.badRequest("请填写回复内容");
        LocalDateTime now = LocalDateTime.now();
        append(id, "USER", userId, ticket.getUserName(), content.trim(), false, now);
        touch(id, "FOLLOWING", now, false);
        sse.publishAfterCommit(() -> sse.notifyAdmins(CsSseService.CsEvent.of(
                CsSseService.MESSAGE, id)));
    }

    /** 用户自行关闭 */
    @Transactional
    public void closeMine(Long userId, Long id) {
        CsTicket ticket = mine(userId, id);
        LocalDateTime now = LocalDateTime.now();
        ticketMapper.update(null, Wrappers.<CsTicket>lambdaUpdate()
                .eq(CsTicket::getId, id)
                .set(CsTicket::getStatus, "CLOSED")
                .set(CsTicket::getClosedAt, now)
                .set(CsTicket::getUpdatedAt, now));
        sse.publishAfterCommit(() -> sse.notifyAdmins(CsSseService.CsEvent.of(
                CsSseService.STATUS, id)));
    }

    // ------------------------------------------------------------------
    //  管理端
    // ------------------------------------------------------------------

    /** 坐席工单列表：按 scopeRegions 收敛（有关联挂牌的区域） */
    public PageData<CsDtos.TicketVO> adminList(String status, Long handlerId,
                                               Boolean onlyUnread, Integer page, Integer size) {
        LambdaQueryWrapper<CsTicket> q = Wrappers.<CsTicket>lambdaQuery();
        if (status != null && !status.isBlank() && STATUSES.contains(status.trim())) {
            q.eq(CsTicket::getStatus, status.trim());
        }
        if (handlerId != null) q.eq(CsTicket::getHandlerId, handlerId);
        if (Boolean.TRUE.equals(onlyUnread)) q.gt(CsTicket::getUnreadAdmin, 0);
        DataScopeService.RegionScope scope = dataScope.current();
        if (scope.restricted()) {
            String exists = scope.existsFor("sl.asset_id");
            q.apply("(cs_ticket.listing_id IS NULL OR EXISTS (SELECT 1 FROM listing sl"
                    + " WHERE sl.id = cs_ticket.listing_id AND " + exists + "))");
        }
        q.orderByDesc(CsTicket::getLastMessageAt);
        return pageOf(q, page, size, true);
    }

    /** 坐席详情：可以看到内部备注；把用户消息标记已读 */
    @Transactional
    public CsDtos.DetailVO adminDetail(Long id) {
        CsTicket ticket = require(id);
        messageMapper.update(null, Wrappers.<CsTicketMessage>lambdaUpdate()
                .eq(CsTicketMessage::getTicketId, id)
                .eq(CsTicketMessage::getSenderType, "USER")
                .isNull(CsTicketMessage::getReadAt)
                .set(CsTicketMessage::getReadAt, LocalDateTime.now()));
        ticketMapper.update(null, Wrappers.<CsTicket>lambdaUpdate()
                .eq(CsTicket::getId, id).set(CsTicket::getUnreadAdmin, 0));
        ticket.setUnreadAdmin(0);
        return new CsDtos.DetailVO(toVO(ticket), messagesOf(id, true));
    }

    /** 认领 / 转交 */
    @Transactional
    public void assign(Long id, AdminPrincipal actor, Long handlerId) {
        CsTicket ticket = require(id);
        if ("CLOSED".equals(ticket.getStatus())) {
            throw BusinessException.badRequest("已关闭的工单不能改派");
        }
        Long target = handlerId == null ? actor.accountId() : handlerId;
        SysUser handler = userMapper.selectById(target);
        if (handler == null) throw BusinessException.badRequest("坐席账号不存在");
        String name = nickname(handler);
        ticketMapper.update(null, Wrappers.<CsTicket>lambdaUpdate()
                .eq(CsTicket::getId, id)
                .set(CsTicket::getHandlerId, target)
                .set(CsTicket::getHandlerName, name)
                .set(CsTicket::getUpdatedAt, LocalDateTime.now()));
        operationLogger.entry(actor, "客服工单", AuditActions.CS_ASSIGN)
                .target(AuditTarget.TICKET, "工单 " + ticket.getTicketNo())
                .detail("认领 / 转交坐席：" + name)
                .diff(ticket.getHandlerName() == null ? "未认领" : ticket.getHandlerName(), name)
                .write();
        sse.publishAfterCommit(() -> sse.notifyAdmins(CsSseService.CsEvent.of(
                CsSseService.STATUS, id)));
    }

    /** 坐席回复（内部备注不通知用户） */
    @Transactional
    public void replyAdmin(Long id, AdminPrincipal actor, String content, boolean internalOnly) {
        CsTicket ticket = require(id);
        if ("CLOSED".equals(ticket.getStatus())) {
            throw BusinessException.badRequest("该工单已关闭，请先重新打开");
        }
        if (!notBlank(content)) throw BusinessException.badRequest("请填写回复内容");
        String name = actor == null ? "系统" : actor.username();
        LocalDateTime now = LocalDateTime.now();
        append(id, "ADMIN", actor == null ? null : actor.accountId(), name,
                content.trim(), internalOnly, now);
        touch(id, "FOLLOWING", now, internalOnly);

        if (!internalOnly) {
            // sys_message 只做"有新回复"的通知，正文仍以工单详情为准
            SysMessage message = new SysMessage();
            message.setUserId(ticket.getUserId());
            message.setMsgType(SysMessage.TYPE_SYSTEM);
            message.setTitle("客服咨询有新回复");
            message.setContent("您提交的「" + ticket.getSubject() + "」已有回复，请到「我的客服」查看。");
            message.setLink("/my/cs?id=" + id);
            message.setIsRead(0);
            sysMessageMapper.insert(message);
        }
        operationLogger.entry(actor, "客服工单", AuditActions.CS_REPLY)
                .target(AuditTarget.TICKET, "工单 " + ticket.getTicketNo())
                .detail(internalOnly ? "添加内部备注（用户不可见）" : "回复用户咨询")
                .diff("用户待回复", internalOnly ? "内部备注已记录" : "已回复并通知用户")
                .write();
        // 内部备注只通知坐席，用户端连"有更新"都不发，避免暴露备注存在
        Long ownerId = ticket.getUserId();
        sse.publishAfterCommit(() -> {
            if (!internalOnly) {
                sse.notifyUser(ownerId, CsSseService.CsEvent.of(CsSseService.MESSAGE, id));
            }
            sse.notifyAdmins(CsSseService.CsEvent.of(CsSseService.MESSAGE, id));
        });
    }

    /** 坐席关闭 */
    @Transactional
    public void closeAdmin(Long id, AdminPrincipal actor, String result) {
        CsTicket ticket = require(id);
        LocalDateTime now = LocalDateTime.now();
        ticketMapper.update(null, Wrappers.<CsTicket>lambdaUpdate()
                .eq(CsTicket::getId, id)
                .set(CsTicket::getStatus, "CLOSED")
                .set(CsTicket::getClosedAt, now)
                .set(CsTicket::getUpdatedAt, now));
        if (notBlank(result)) {
            append(id, "SYSTEM", actor == null ? null : actor.accountId(), "系统",
                    "工单关闭：" + result.trim(), false, now);
        }
        operationLogger.entry(actor, "客服工单", AuditActions.CS_CLOSE)
                .target(AuditTarget.TICKET, "工单 " + ticket.getTicketNo())
                .detail(notBlank(result) ? "关闭工单，结论：" + result.trim() : "关闭工单")
                .diff(ticket.getStatus(), "已关闭")
                .write();
        Long ownerId = ticket.getUserId();
        sse.publishAfterCommit(() -> {
            sse.notifyUser(ownerId, CsSseService.CsEvent.of(CsSseService.STATUS, id));
            sse.notifyAdmins(CsSseService.CsEvent.of(CsSseService.STATUS, id));
        });
    }

    /** 重新打开 */
    @Transactional
    public void reopen(Long id, AdminPrincipal actor) {
        CsTicket ticket = require(id);
        ticketMapper.update(null, Wrappers.<CsTicket>lambdaUpdate()
                .eq(CsTicket::getId, id)
                .set(CsTicket::getStatus, "FOLLOWING")
                .set(CsTicket::getClosedAt, null)
                .set(CsTicket::getUpdatedAt, LocalDateTime.now()));
        operationLogger.entry(actor, "客服工单", AuditActions.CS_REOPEN)
                .target(AuditTarget.TICKET, "工单 " + ticket.getTicketNo())
                .detail("重新打开已关闭的咨询")
                .diff("已关闭", "跟进中")
                .write();
        Long ownerId = ticket.getUserId();
        sse.publishAfterCommit(() -> {
            sse.notifyUser(ownerId, CsSseService.CsEvent.of(CsSseService.STATUS, id));
            sse.notifyAdmins(CsSseService.CsEvent.of(CsSseService.STATUS, id));
        });
    }

    /** 坐席未读总数（顶栏角标） */
    public int adminUnread() {
        Long n = ticketMapper.selectCount(Wrappers.<CsTicket>lambdaQuery()
                .ne(CsTicket::getStatus, "CLOSED").gt(CsTicket::getUnreadAdmin, 0));
        return n == null ? 0 : n.intValue();
    }

    /** 当前用户未读总数（右下角客服图标角标） */
    public int myUnread(Long userId) {
        Long n = ticketMapper.selectCount(Wrappers.<CsTicket>lambdaQuery()
                .eq(CsTicket::getUserId, userId).gt(CsTicket::getUnreadUser, 0));
        return n == null ? 0 : n.intValue();
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    private CsTicket require(Long id) {
        CsTicket ticket = id == null ? null : ticketMapper.selectById(id);
        if (ticket == null) throw BusinessException.notFound("客服工单不存在");
        return ticket;
    }

    private CsTicket mine(Long userId, Long id) {
        CsTicket ticket = require(id);
        if (!java.util.Objects.equals(ticket.getUserId(), userId)) {
            throw BusinessException.notFound("客服工单不存在");
        }
        return ticket;
    }

    private void append(Long ticketId, String senderType, Long senderId, String senderName,
                        String content, boolean internalOnly, LocalDateTime at) {
        CsTicketMessage message = new CsTicketMessage();
        message.setTicketId(ticketId);
        message.setSenderType(senderType);
        message.setSenderId(senderId);
        message.setSenderName(senderName);
        message.setContent(content);
        message.setInternalOnly(internalOnly ? 1 : 0);
        message.setCreatedAt(at);
        messageMapper.insert(message);
    }

    /** 更新工单的最新消息时间、状态与对侧未读计数 */
    private void touch(Long id, String status, LocalDateTime at, boolean internalOnly) {
        LambdaUpdateWrapper<CsTicket> update = Wrappers.<CsTicket>lambdaUpdate()
                .eq(CsTicket::getId, id)
                .set(CsTicket::getLastMessageAt, at)
                .set(CsTicket::getUpdatedAt, at)
                .set(CsTicket::getStatus, status);
        if (!internalOnly) update.set(CsTicket::getUnreadUser, 1);
        ticketMapper.update(null, update);
    }

    private PageData<CsDtos.TicketVO> pageOf(LambdaQueryWrapper<CsTicket> q,
                                             Integer page, Integer size, boolean admin) {
        int p = page == null || page < 1 ? 1 : page;
        int s = size == null || size < 1 ? 20 : Math.min(size, 100);
        Long total = ticketMapper.selectCount(q);
        List<CsTicket> rows = ticketMapper.selectList(q.last("LIMIT " + s + " OFFSET " + (p - 1) * s));
        if (rows.isEmpty()) return PageData.of(List.of(), total == null ? 0 : total, p, s);

        List<Long> ids = rows.stream().map(CsTicket::getId).toList();
        List<CsTicketMessage> messages = messageMapper.selectList(
                Wrappers.<CsTicketMessage>lambdaQuery()
                        .in(CsTicketMessage::getTicketId, ids)
                        .orderByDesc(CsTicketMessage::getId));
        Map<Long, String> last = new LinkedHashMap<>();
        for (CsTicketMessage m : messages) {
            if (m.getInternalOnly() != null && m.getInternalOnly() == 1 && !admin) continue;
            last.putIfAbsent(m.getTicketId(), m.getContent());
        }
        List<CsDtos.TicketVO> vos = new ArrayList<>();
        for (CsTicket t : rows) {
            int unread = admin ? nvl(t.getUnreadAdmin()) : nvl(t.getUnreadUser());
            vos.add(new CsDtos.TicketVO(t.getId(), t.getTicketNo(), t.getUserId(), t.getUserName(),
                    t.getCategory(), t.getSubject(), t.getStatus(), t.getHandlerName(), t.getListingId(),
                    t.getSessionId(), t.getPriority(), unread,
                    trimTo(last.get(t.getId()), 80), t.getLastMessageAt(),
                    t.getCreatedAt(), t.getClosedAt()));
        }
        return PageData.of(vos, total == null ? 0 : total, p, s);
    }

    private CsDtos.TicketVO toVO(CsTicket t) {
        String last = null;
        CsTicketMessage m = messageMapper.selectOne(Wrappers.<CsTicketMessage>lambdaQuery()
                .eq(CsTicketMessage::getTicketId, t.getId())
                .eq(CsTicketMessage::getInternalOnly, 0)
                .orderByDesc(CsTicketMessage::getId)
                .last("LIMIT 1"));
        if (m != null) last = trimTo(m.getContent(), 80);
        return new CsDtos.TicketVO(t.getId(), t.getTicketNo(), t.getUserId(), t.getUserName(),
                t.getCategory(), t.getSubject(), t.getStatus(), t.getHandlerName(),
                t.getListingId(), t.getSessionId(), t.getPriority(),
                nvl(t.getUnreadUser()), last, t.getLastMessageAt(), t.getCreatedAt(), t.getClosedAt());
    }

    private List<CsDtos.MessageVO> messagesOf(Long ticketId, boolean admin) {
        LambdaQueryWrapper<CsTicketMessage> q = Wrappers.<CsTicketMessage>lambdaQuery()
                .eq(CsTicketMessage::getTicketId, ticketId)
                .orderByAsc(CsTicketMessage::getId);
        if (!admin) q.eq(CsTicketMessage::getInternalOnly, 0);
        return messageMapper.selectList(q).stream()
                .map(m -> new CsDtos.MessageVO(m.getId(), m.getSenderType(), m.getSenderName(),
                        m.getContent(), m.getInternalOnly() != null && m.getInternalOnly() == 1,
                        m.getCreatedAt()))
                .toList();
    }

    private String nextTicketNo() {
        String rand = UUID.randomUUID().toString().replace("-", "").substring(0, 4).toUpperCase();
        return "CS" + LocalDateTime.now().format(STAMP) + "-" + rand;
    }

    private String nickname(SysUser user) {
        if (user == null) return "未知";
        return user.getNickname() == null || user.getNickname().isBlank()
                ? user.getUsername() : user.getNickname();
    }

    private String categoryLabel(String category) {
        if (category == null) return "其它";
        return switch (category) {
            case "ASSET" -> "资产咨询";
            case "QUALIFICATION" -> "资质认证";
            case "AUCTION" -> "法拍咨询";
            case "CONSIGN" -> "委托咨询";
            default -> "其它";
        };
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private static String trimTo(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
