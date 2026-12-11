package com.asset.module.invite.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.invite.dto.InviteDtos;
import com.asset.module.invite.entity.InviteCode;
import com.asset.module.invite.mapper.InviteCodeMapper;
import com.asset.security.AdminPrincipal;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 邀请码管理：生成、作废、删除、查询。
 *
 * <p>邀请码不是"优惠券"，而是**企业注册的准入凭证**，所以：
 * <ol>
 *   <li>一个码只能被一家企业用掉：注册时的条件更新 {@code WHERE status='UNUSED'} 保证并发唯一；</li>
 *   <li>作废必须写原因：事后要能解释"为什么这个码用不了"；</li>
 *   <li>删除只做逻辑删除，且**只有系统管理员/超管能删**——已使用的码关联着一家企业，
 *       删掉会让"这家企业当初凭什么进来的"无从追溯；</li>
 *   <li>过期是推导值，不做定时改写：省一个定时任务，也不会出现"过期状态写错了"。</li>
 * </ol>
 */
@Service
public class InviteCodeService {

    private static final Logger log = LoggerFactory.getLogger(InviteCodeService.class);

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DATETIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** 去掉易混字符（0/O、1/I/L） */
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXY23456789";
    private static final SecureRandom RANDOM = new SecureRandom();
    /** 单次生成上限：一次几百个既用不上，也让响应难读 */
    private static final int MAX_GENERATE = 50;

    /** 前端状态：EXPIRED / VOID 是推导出来的 */
    public static final String EXPIRED = "EXPIRED";
    public static final String VOID = "VOID";

    private final InviteCodeMapper mapper;
    private final SysUserMapper userMapper;
    private final AdminOperationLogger operationLogger;

    public InviteCodeService(InviteCodeMapper mapper,
                             SysUserMapper userMapper,
                             AdminOperationLogger operationLogger) {
        this.mapper = mapper;
        this.userMapper = userMapper;
        this.operationLogger = operationLogger;
    }

    // ------------------------------------------------------------------
    //  查询
    // ------------------------------------------------------------------

    public List<InviteDtos.InviteCodeVO> list(String status, String keyword) {
        LambdaQueryWrapper<InviteCode> wrapper = Wrappers.<InviteCode>lambdaQuery();
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(InviteCode::getCode, kw)
                    .or().like(InviteCode::getRemark, kw)
                    .or().like(InviteCode::getCompanyHint, kw));
        }
        List<InviteCode> rows = mapper.selectList(wrapper
                .orderByAsc(InviteCode::getStatus)
                .orderByDesc(InviteCode::getCreatedAt)
                .orderByDesc(InviteCode::getId));

        Map<Long, String> companies = boundCompanies(rows);
        List<InviteDtos.InviteCodeVO> result = new ArrayList<>(rows.size());
        for (InviteCode c : rows) {
            InviteDtos.InviteCodeVO vo = toVO(c, companies);
            // 状态筛选放在内存里：EXPIRED 是推导值，SQL 里筛不出来
            if (status != null && !status.isBlank() && !status.equalsIgnoreCase(vo.status())) continue;
            result.add(vo);
        }
        return result;
    }

    // ------------------------------------------------------------------
    //  写
    // ------------------------------------------------------------------

    @Transactional
    public List<InviteDtos.InviteCodeVO> generate(AdminPrincipal actor,
                                                  InviteDtos.GenerateRequest request) {
        int count = request.count() == null ? 1 : request.count();
        int validDays = request.validDays() == null ? 90 : request.validDays();
        if (count < 1 || count > MAX_GENERATE) {
            throw BusinessException.badRequest("单次生成数量需在 1-" + MAX_GENERATE + " 之间");
        }
        if (validDays < 1) throw BusinessException.badRequest("有效期需大于 0 天");

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime expireAt = now.plusDays(validDays);
        String remark = request.remark() == null || request.remark().isBlank()
                ? null : request.remark().trim();

        List<InviteDtos.InviteCodeVO> created = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            InviteCode record = new InviteCode();
            record.setCode(nextCode());
            record.setStatus(InviteCode.UNUSED);
            record.setExpireAt(expireAt);
            record.setRemark(remark);
            record.setCreatedBy(actor == null ? null : actor.accountId());
            record.setCreatedAt(now);
            record.setDeleted(0);
            mapper.insert(record);
            created.add(toVO(record, Map.of()));
        }
        operationLogger.log(actor, "邀请码", "GENERATE_INVITE", "邀请码", "邀请码 " + count + " 个",
                "生成邀请码",
                "生成 " + count + " 个（有效期 " + validDays + " 天）" + (remark == null ? "" : "，备注：" + remark),
                "未生成", "新生成 " + count + " 个");
        log.info("管理员 {} 生成 {} 个邀请码，有效期 {} 天", actor == null ? "-" : actor.username(), count, validDays);
        return created;
    }

    @Transactional
    public void voidCode(AdminPrincipal actor, Long id, String reason) {
        InviteCode record = require(id);
        if (InviteCode.USED.equals(record.getStatus())) {
            throw BusinessException.badRequest("已使用的邀请码不可作废");
        }
        if (InviteCode.DISABLED.equals(record.getStatus())) {
            throw BusinessException.badRequest("该邀请码已作废");
        }
        if (reason == null || reason.isBlank()) throw BusinessException.badRequest("请填写作废原因");

        mapper.update(null, Wrappers.<InviteCode>lambdaUpdate()
                .eq(InviteCode::getId, id)
                .eq(InviteCode::getStatus, InviteCode.UNUSED)
                .set(InviteCode::getStatus, InviteCode.DISABLED)
                .set(InviteCode::getVoidReason, reason.trim())
                .set(InviteCode::getVoidedAt, LocalDateTime.now())
                .set(InviteCode::getVoidedBy, actor == null ? null : actor.accountId()));
        operationLogger.log(actor, "邀请码", "VOID_INVITE", "邀请码", record.getCode(),
                "作废邀请码", "作废原因：" + reason.trim(),
                "未使用", "已作废");
    }

    @Transactional
    public void delete(AdminPrincipal actor, Long id) {
        // 与前端一致：只有系统管理员 / 超管能删（运营只能作废）
        if (actor == null || (!actor.isSystem() && !actor.isSuper())) {
            throw BusinessException.forbidden("仅系统管理员或超级管理员可删除邀请码");
        }
        InviteCode record = require(id);
        if (InviteCode.USED.equals(record.getStatus())) {
            throw BusinessException.badRequest("已使用的邀请码不可删除，请改用「作废」保留记录");
        }
        // 一次 SQL 同时写 deleted 与 deleted_at，绕开 @TableLogic 的自动条件
        mapper.softDelete(id);
        operationLogger.log(actor, "邀请码", "DELETE_INVITE", "邀请码", record.getCode(),
                "删除邀请码", "逻辑删除（数据仍留库备查）",
                "存在", "已删除");
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    private InviteCode require(Long id) {
        InviteCode record = id == null ? null : mapper.selectById(id);
        if (record == null) throw BusinessException.notFound("邀请码不存在");
        return record;
    }

    /** 已使用码绑定的企业名：一次批量查，避免列表 N+1 */
    private Map<Long, String> boundCompanies(List<InviteCode> rows) {
        Set<Long> ids = new java.util.LinkedHashSet<>();
        for (InviteCode c : rows) {
            if (c.getUsedBy() != null) ids.add(c.getUsedBy());
        }
        if (ids.isEmpty()) return Map.of();
        Map<Long, String> map = new HashMap<>();
        for (SysUser u : userMapper.selectBatchIds(ids)) {
            String name = u.getCompany() == null || u.getCompany().isBlank() ? u.getNickname() : u.getCompany();
            map.put(u.getId(), name);
        }
        return map;
    }

    private InviteDtos.InviteCodeVO toVO(InviteCode c, Map<Long, String> companies) {
        boolean expired = InviteCode.UNUSED.equals(c.getStatus())
                && c.getExpireAt() != null && c.getExpireAt().isBefore(LocalDateTime.now());
        String status = InviteCode.DISABLED.equals(c.getStatus()) ? VOID
                : expired ? EXPIRED : c.getStatus();
        return new InviteDtos.InviteCodeVO(
                c.getId(),
                c.getCode(),
                status,
                c.getExpireAt() == null ? "" : c.getExpireAt().format(DATE),
                c.getUsedBy() == null ? null : companies.get(c.getUsedBy()),
                c.getUsedBy(),
                c.getRemark(),
                c.getCreatedAt() == null ? "" : c.getCreatedAt().format(DATETIME),
                c.getUsedAt() == null ? null : c.getUsedAt().format(DATETIME),
                c.getVoidReason(),
                c.getDeleted() != null && c.getDeleted() == 1,
                c.getDeletedAt() == null ? null : c.getDeletedAt().format(DATETIME));
    }

    /** 生成唯一码：查库确认，避免极小概率撞码 */
    private String nextCode() {
        for (int i = 0; i < 10; i++) {
            StringBuilder sb = new StringBuilder("AP");
            for (int j = 0; j < 6; j++) sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            String code = sb.toString();
            boolean exists = mapper.exists(Wrappers.<InviteCode>lambdaQuery().eq(InviteCode::getCode, code));
            if (!exists) return code;
        }
        throw new BusinessException("邀请码生成失败，请重试");
    }

    /** 供测试/校对用：今天之后 N 天的日期文本 */
    static String dateAfter(int days) {
        return LocalDate.now().plusDays(days).format(DATE);
    }
}
