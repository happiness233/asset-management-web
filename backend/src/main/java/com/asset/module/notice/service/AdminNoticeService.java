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
                    n.getSenderName(), n.getSenderRole(), n.getTargetRole(),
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

    /** 可见范围：定向消息 > 层级广播。两段必须都在括号里，否则 OR 会把权限条件整段短路 */
    private LambdaQueryWrapper<AdminNotice> visible(Long accountId, String role) {
        String idText = String.valueOf(accountId);
        return Wrappers.<AdminNotice>lambdaQuery()
                .and(w -> w
                        .apply("JSON_CONTAINS(to_account_ids, {0})", idText)
                        .or(x -> x.isNull(AdminNotice::getToAccountIds)
                                .and(y -> y.eq(AdminNotice::getTargetRole, "ALL")
                                        .or()
                                        .eq(AdminNotice::getTargetRole, role))));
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
     * 管理员主动发送协同消息。
     *
     * <p>指定接收人时逐个校验「存在 + 是启用中的管理员」，避免消息发进黑洞。
     */
    @Transactional
    public void send(AdminPrincipal actor, NoticeDtos.SendRequest request) {
        String title = request.title() == null ? "" : request.title().trim();
        String content = request.content() == null ? "" : request.content().trim();
        if (title.isEmpty() || content.isEmpty()) throw BusinessException.badRequest("请填写标题与内容");

        String target = request.target() == null ? "ALL" : request.target().toUpperCase();
        List<Long> receivers = request.toAccountIds() == null ? List.of()
                : request.toAccountIds().stream().filter(java.util.Objects::nonNull).distinct().toList();

        if (!receivers.isEmpty()) {
            List<SysUser> users = userMapper.selectList(Wrappers.<SysUser>lambdaQuery()
                    .in(SysUser::getId, receivers)
                    .eq(SysUser::getRole, "ADMIN")
                    .eq(SysUser::getStatus, 1));
            if (users.size() != receivers.size()) {
                throw BusinessException.badRequest("所选接收人不存在或已停用，请重新选择");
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
                .detail("发送给 " + scope + "：" + title)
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
