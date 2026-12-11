package com.asset.module.notice.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.admin.service.AuditActions;
import com.asset.module.admin.service.AuditTarget;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.notice.dto.NoticeDtos;
import com.asset.module.notice.entity.AdminNotice;
import com.asset.module.notice.mapper.AdminNoticeMapper;
import com.asset.security.AdminPrincipal;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 后台协同消息：管理员待办 + 管理员之间沟通。
 *
 * <p>三条约束：
 * <ol>
 *   <li><b>接收范围由服务端判定</b>：{@code to_account_ids} 非空时只看该数组，
 *       否则看 {@code target_role}（ALL 或本人层级）。改 URL 里的 id 也读不到别人的消息；</li>
 *   <li><b>已读按人隔离</b>：写在 {@code sys_admin_notice_read}，
 *       主键冲突用 INSERT IGNORE 吞掉，重复点击不报错；</li>
 *   <li><b>系统事件不经过前端</b>：解封 / 注销 / 待审 / 锁定这些由服务端在业务事务里
 *       直接写库，前端在真实模式下不再推本地假消息（否则运营会看到两条重复待办）。</li>
 * </ol>
 */
@Service
public class AdminNoticeService {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> TARGETS = Set.of("ALL", "SYSTEM", "SUPER", "ADMIN");
    /** 单页上限：协同消息是通知型数据，不做分页但也不能无限拉 */
    private static final int MAX_ROWS = 500;

    private final AdminNoticeMapper mapper;
    private final SysUserMapper userMapper;
    private final AdminOperationLogger operationLogger;
    private final ObjectMapper json = new ObjectMapper();

    public AdminNoticeService(AdminNoticeMapper mapper,
                              SysUserMapper userMapper,
                              AdminOperationLogger operationLogger) {
        this.mapper = mapper;
        this.userMapper = userMapper;
        this.operationLogger = operationLogger;
    }

    // ------------------------------------------------------------------
    //  读
    // ------------------------------------------------------------------

    public List<NoticeDtos.NoticeVO> list(Long accountId, String role) {
        LambdaQueryWrapper<AdminNotice> wrapper = visible(accountId, role)
                .orderByDesc(AdminNotice::getCreatedAt)
                .orderByDesc(AdminNotice::getId)
                .last("LIMIT " + MAX_ROWS);
        List<AdminNotice> rows = mapper.selectList(wrapper);
        Set<Long> readIds = new HashSet<>(mapper.readNoticeIds(accountId));
        List<NoticeDtos.NoticeVO> result = new ArrayList<>(rows.size());
        for (AdminNotice n : rows) {
            result.add(new NoticeDtos.NoticeVO(
                    n.getId(), n.getKind(), n.getTitle(), n.getContent(), n.getLink(),
                    n.getSenderName(), n.getSenderRole(), n.getCreatedBy(), n.getTargetRole(),
                    parseIds(n.getToAccountIds()), readIds.contains(n.getId()),
                    n.getCreatedAt() == null ? "" : n.getCreatedAt().format(FMT)));
        }
        return result;
    }

    public long unreadCount(Long accountId, String role) {
        List<AdminNotice> rows = mapper.selectList(visible(accountId, role));
        if (rows.isEmpty()) return 0L;
        Set<Long> readIds = new HashSet<>(mapper.readNoticeIds(accountId));
        return rows.stream().filter(n -> !readIds.contains(n.getId())).count();
    }

    /**
     * 可见范围：定向消息 > 层级广播。两段必须都在括号里，否则 OR 会把权限条件整段短路。
     *
     * <p>最后一段排除本人已「清空已读」的消息（{@code sys_admin_notice_read.cleared=1}）：
     * 清空是"从自己列表隐藏"，通知本体与其他人的可见性都不变，所以必须按 accountId 过滤。
     * 注意不能只靠 {@code readNoticeIds} 跳过——那样消息会留在列表里却被当成未读，
     * 未读数反而增加。
     */
    private LambdaQueryWrapper<AdminNotice> visible(Long accountId, String role) {
        String idText = String.valueOf(accountId);
        return Wrappers.<AdminNotice>lambdaQuery()
                .and(w -> w
                        .apply("JSON_CONTAINS(to_account_ids, {0})", idText)
                        .or(x -> x.isNull(AdminNotice::getToAccountIds)
                                .and(y -> y.eq(AdminNotice::getTargetRole, "ALL")
                                        .or()
                                        .eq(AdminNotice::getTargetRole, role))))
                .apply("NOT EXISTS (SELECT 1 FROM sys_admin_notice_read cr"
                        + " WHERE cr.notice_id = sys_admin_notice.id"
                        + " AND cr.account_id = {0} AND cr.cleared = 1)", accountId);
    }

    // ------------------------------------------------------------------
    //  写
    // ------------------------------------------------------------------

    public void markRead(Long accountId, Long id) {
        AdminNotice notice = id == null ? null : mapper.selectById(id);
        if (notice == null) throw BusinessException.notFound("消息不存在");
        // 不是自己的消息就当不存在处理：既不确认存在性，也不允许把他人的消息标已读
        if (!canSee(notice, accountId, currentRole())) throw BusinessException.notFound("消息不存在");
        mapper.markRead(id, accountId);
    }

    public int markAllRead(Long accountId, String role) {
        return mapper.markAllRead(accountId, String.valueOf(accountId), role == null ? "ADMIN" : role);
    }

    /**
     * 手动清空已读：只把本人已读过的消息从自己列表隐藏，通知本体与其他人的已读状态都不动。
     *
     * <p>通过 {@code cleared=1} 实现而不是删除行——删已读行会让消息重新变回未读，
     * 删通知本体会让还没读的管理员也看不到。这是"按人隐藏"的唯一正确做法。
     */
    @Transactional
    public int clearRead(AdminPrincipal actor) {
        int count = mapper.clearRead(actor.accountId());
        if (count > 0) {
            operationLogger.entry(actor, "协同消息", AuditActions.ADMIN_NOTICE)
                    .target(AuditTarget.NOTICE, "清空已读")
                    .detail("从自己列表隐藏 " + count + " 条已读协同消息（不影响其他管理员）")
                    .diff("已读 " + count + " 条", "已隐藏 0 条未读")
                    .write();
        }
        return count;
    }

    /**
     * 定时清理入口：删除「超过保留期且已读过」的通知本体及其全部已读关联。
     *
     * @return 本轮物理删除的通知条数（供 job 汇总审计，有变化才写日志）
     */
    @Transactional
    public int purgeExpired(int retentionDays) {
        int days = retentionDays > 0 ? retentionDays : 30;
        LocalDateTime cutoff = LocalDateTime.now().minusDays(days);
        int notices = mapper.deleteExpiredRead(cutoff);
        if (notices > 0) mapper.deleteOrphanReads();
        return notices;
    }

    /**
     * 管理员主动发送协同消息；带 {@code replyTo} 时为「回复」模式。
     *
     * <p>指定接收人时逐个校验「存在 + 是启用中的管理员」，避免消息发进黑洞。
     *
     * <p>回复模式的两条铁律：
     * <ol>
     *   <li><b>接收人由服务端推定</b>：取原消息的 {@code created_by}，完全忽略前端传来的
     *       {@code target/toAccountIds}，防止把回复偷偷发给别人；</li>
     *   <li><b>先校验可见性</b>：当前管理员必须能看见原消息（与 {@code markRead} 同一口径），
     *       否则一律当「消息不存在」返回 404，既不确认存在性也不允许回复。</li>
     * </ol>
     */
    @Transactional
    public void send(AdminPrincipal actor, NoticeDtos.SendRequest request) {
        String title = request.title() == null ? "" : request.title().trim();
        String content = request.content() == null ? "" : request.content().trim();
        if (title.isEmpty() || content.isEmpty()) throw BusinessException.badRequest("请填写标题与内容");

        String target = request.target() == null ? "ALL" : request.target().toUpperCase();
        List<Long> receivers = request.toAccountIds() == null ? List.of()
                : request.toAccountIds().stream().filter(java.util.Objects::nonNull).distinct().toList();

        Long replyTo = request.replyTo();
        if (replyTo != null) {
            // ---- 回复模式：接收人由服务端锁定为原消息作者，忽略前端传的接收人 ----
            AdminNotice origin = mapper.selectById(replyTo);
            if (origin == null || !canSee(origin, actor.accountId(), actor.adminRole())) {
                // 不存在 or 越权，统一 404：不泄露他人消息的存在性
                throw BusinessException.notFound("消息不存在");
            }
            Long authorId = origin.getCreatedBy();
            if (authorId == null) throw BusinessException.badRequest("系统通知不支持回复");
            if (authorId.equals(actor.accountId())) throw BusinessException.badRequest("不能回复自己发的消息");
            receivers = List.of(authorId);
            target = "ALL";

            // 标题/内容自动补上下文，超长截断以免触发字段长度限制
            if (!title.startsWith("Re:")) title = "Re: " + title;
            if (title.length() > 200) title = title.substring(0, 200);
            String quote = "【回复 " + origin.getSenderName() + "：" + origin.getTitle() + "】\n"
                    + (origin.getContent() == null ? "" : origin.getContent());
            if (quote.length() > 400) quote = quote.substring(0, 400) + "…";
            content = quote + "\n\n" + content;
            if (content.length() > 1000) content = content.substring(0, 1000);
        }

        if (!receivers.isEmpty()) {
            List<SysUser> users = userMapper.selectList(Wrappers.<SysUser>lambdaQuery()
                    .in(SysUser::getId, receivers)
                    .eq(SysUser::getRole, "ADMIN")
                    .eq(SysUser::getStatus, 1));
            if (users.size() != receivers.size()) {
                throw BusinessException.badRequest(
                        replyTo != null ? "原消息发送人已停用，无法回复" : "所选接收人不存在或已停用，请重新选择");
            }
            target = "ALL"; // 定向消息的 target 只作兜底展示，真实范围由 to_account_ids 决定
        } else if (!TARGETS.contains(target)) {
            throw BusinessException.badRequest("接收范围不合法");
        }

        SysUser me = userMapper.selectById(actor.accountId());
        String senderName = me == null ? actor.username()
                : (me.getNickname() == null || me.getNickname().isBlank() ? me.getUsername() : me.getNickname());

        AdminNotice notice = new AdminNotice();
        notice.setKind("MANUAL");
        notice.setTitle(title);
        notice.setContent(content);
        notice.setSenderName(senderName);
        notice.setSenderRole(actor.adminRole());
        notice.setTargetRole(target);
        notice.setToAccountIds(receivers.isEmpty() ? null : writeIds(receivers));
        notice.setCreatedBy(actor.accountId());
        notice.setCreatedAt(LocalDateTime.now());
        mapper.insert(notice);

        String scope = receivers.isEmpty()
                ? ("ALL".equals(target) ? "全部管理员"
                : "SYSTEM".equals(target) ? "系统管理员"
                : "SUPER".equals(target) ? "超级管理员" : "运营管理员")
                : "指定 " + receivers.size() + " 人";
        operationLogger.entry(actor, "协同消息", AuditActions.ADMIN_NOTICE)
                .target(AuditTarget.NOTICE, title)
                .detail((replyTo == null ? "发送给 " : "回复消息 #" + replyTo + " 给 ") + scope + "：" + title)
                .diff("未发送", "已送达（" + scope + "）")
                .write();
    }

    /** 系统事件写入（无发送人）：业务事务内调用，失败不影响主流程由调用方决定 */
    public void push(String kind, String title, String content, String link, String target) {
        AdminNotice notice = new AdminNotice();
        notice.setKind(kind);
        notice.setTitle(title);
        notice.setContent(content);
        notice.setLink(link);
        notice.setSenderName("系统");
        notice.setTargetRole(target == null || !TARGETS.contains(target) ? "ALL" : target);
        notice.setCreatedAt(LocalDateTime.now());
        mapper.insert(notice);
    }

    /** 定向系统事件：只给指定管理员（权限变更、新设备登录提醒等） */
    public void pushTo(String kind, String title, String content, String link, List<Long> accountIds) {
        if (accountIds == null || accountIds.isEmpty()) return;
        AdminNotice notice = new AdminNotice();
        notice.setKind(kind);
        notice.setTitle(title);
        notice.setContent(content);
        notice.setLink(link);
        notice.setSenderName("系统");
        notice.setTargetRole("ALL");
        notice.setToAccountIds(writeIds(accountIds));
        notice.setCreatedAt(LocalDateTime.now());
        mapper.insert(notice);
    }

    /** 可选接收人：只给启用中的管理员，按层级排序 */
    public List<NoticeDtos.ContactVO> contacts() {
        List<SysUser> admins = userMapper.selectList(Wrappers.<SysUser>lambdaQuery()
                .eq(SysUser::getRole, "ADMIN")
                .eq(SysUser::getStatus, 1));
        List<NoticeDtos.ContactVO> result = new ArrayList<>(admins.size());
        for (SysUser u : admins) {
            String display = u.getNickname() == null || u.getNickname().isBlank()
                    ? u.getUsername() : u.getNickname();
            result.add(new NoticeDtos.ContactVO(u.getId(), u.getUsername(), display,
                    u.getAdminRole() == null ? "ADMIN" : u.getAdminRole()));
        }
        result.sort(Comparator
                .comparingInt((NoticeDtos.ContactVO c) -> weight(c.adminRole()))
                .thenComparing(NoticeDtos.ContactVO::displayName));
        return result;
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    private int weight(String role) {
        if ("SYSTEM".equals(role)) return 0;
        if ("SUPER".equals(role)) return 1;
        return 2;
    }

    private String currentRole() {
        AdminPrincipal p = com.asset.security.AuthContext.get();
        return p == null ? null : p.adminRole();
    }

    private boolean canSee(AdminNotice n, Long accountId, String role) {
        List<Long> direct = parseIds(n.getToAccountIds());
        if (!direct.isEmpty()) return direct.contains(accountId);
        return "ALL".equals(n.getTargetRole()) || (role != null && role.equals(n.getTargetRole()));
    }

    private String writeIds(List<Long> ids) {
        try {
            return json.writeValueAsString(ids);
        } catch (Exception e) {
            return null;
        }
    }

    private List<Long> parseIds(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try {
            return json.readValue(raw, new TypeReference<List<Long>>() { });
        } catch (Exception e) {
            return List.of();
        }
    }
}
