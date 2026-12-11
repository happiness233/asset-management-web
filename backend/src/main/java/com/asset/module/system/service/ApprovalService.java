package com.asset.module.system.service;

import com.asset.common.crypto.CryptoService;
import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminAccountService;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.auth.service.MfaService;
import com.asset.module.system.entity.SensitiveApproval;
import com.asset.module.system.entity.SecurityPolicy;
import com.asset.module.system.mapper.SensitiveApprovalMapper;
import com.asset.security.AdminPrincipal;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 敏感操作双人复核。
 *
 * <p>三个不能省的规则：
 * <ol>
 *   <li><b>发起人不能给自己复核</b>：否则"双人"就是一句文案；</li>
 *   <li><b>批准即执行，执行结果写回单据</b>：避免批准了却什么都没发生
 *       比不复核更糟——审计上看起来有人批过，数据却没变；</li>
 *   <li><b>密码类参数只存密文，执行后清空</b>：审批单是长期留档的审计材料，
 *       不能在里面躺着别人的新密码明文。</li>
 * </ol>
 *
 * <p>其余细节：24 小时未处理自动过期（惰性判定，列表接口会顺手收口）、
 * 单据必须由本人撤回、策略里 `dual_approval=false` 时不允许再发起（此时直接执行即可）。
 */
@Service
public class ApprovalService {

    private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);

    /** 支持的敏感动作：清空业务数据属于运维操作，不在这里开放 */
    private static final Set<String> ACTIONS = Set.of("DELETE_ADMIN", "TOGGLE_ADMIN", "RESET_ADMIN_PWD");

    private static final Map<String, String> ACTION_LABELS = Map.of(
            "DELETE_ADMIN", "删除管理员",
            "TOGGLE_ADMIN", "停用 / 启用管理员",
            "RESET_ADMIN_PWD", "重置管理员密码");

    /** 复核单有效期 */
    private static final int EXPIRE_HOURS = 24;

    private final SensitiveApprovalMapper mapper;
    private final AdminAccountService accountService;
    private final MfaService mfaService;
    private final SecurityPolicyService policyService;
    private final AdminOperationLogger operationLogger;
    private final CryptoService cryptoService;
    private final ObjectMapper objectMapper;

    public ApprovalService(SensitiveApprovalMapper mapper,
                           AdminAccountService accountService,
                           MfaService mfaService,
                           SecurityPolicyService policyService,
                           AdminOperationLogger operationLogger,
                           CryptoService cryptoService,
                           ObjectMapper objectMapper) {
        this.mapper = mapper;
        this.accountService = accountService;
        this.mfaService = mfaService;
        this.policyService = policyService;
        this.operationLogger = operationLogger;
        this.cryptoService = cryptoService;
        this.objectMapper = objectMapper;
    }

    /** 复核单列表（待处理在前，其次按时间倒序；顺手把超期的置为 EXPIRED） */
    public List<Map<String, Object>> list() {
        expirePending();
        return mapper.selectList(Wrappers.<SensitiveApproval>lambdaQuery()
                        .orderByAsc(SensitiveApproval::getStatus)
                        .orderByDesc(SensitiveApproval::getRequestedAt))
                .stream().map(this::toVO).toList();
    }

    public long pendingCount() {
        expirePending();
        Long c = mapper.selectCount(Wrappers.<SensitiveApproval>lambdaQuery()
                .eq(SensitiveApproval::getStatus, "PENDING"));
        return c == null ? 0 : c;
    }

    /**
     * 发起复核。
     *
     * @param action     DELETE_ADMIN / TOGGLE_ADMIN / RESET_ADMIN_PWD
     * @param targetId   被操作的管理员 ID
     * @param payload    执行参数：重置密码传 {@code password}，停用/启用传 {@code enabled}
     * @param mfaCode    动态口令（策略开启时必填）
     */
    @Transactional
    public Map<String, Object> create(String action,
                                      Long targetId,
                                      String targetName,
                                      String summary,
                                      Map<String, Object> payload,
                                      String mfaCode,
                                      AdminPrincipal actor) {
        if (actor == null) throw BusinessException.unauthorized("登录状态已失效，请重新登录");
        String act = action == null ? "" : action.trim().toUpperCase();
        if (!ACTIONS.contains(act)) {
            throw BusinessException.badRequest("不支持的复核动作：" + action
                    + "（可清空业务数据类操作不开放线上复核）");
        }
        SecurityPolicy policy = policyService.load();
        if (policy.getDualApproval() == null || policy.getDualApproval() != 1) {
            throw BusinessException.badRequest("当前未开启双人复核，可直接执行该操作");
        }
        if (targetId == null) throw BusinessException.badRequest("缺少操作对象");

        // 发起时先做一次二次验证：复核单本身也是"我要动别人账号"的意愿表达
        mfaService.verifySensitive(actor, mfaCode);

        SensitiveApproval row = new SensitiveApproval();
        row.setAction(act);
        row.setTargetId(targetId);
        row.setTargetName(targetName == null ? "" : targetName);
        row.setSummary(summary == null || summary.isBlank()
                ? ACTION_LABELS.get(act) : summary.trim());
        row.setPayloadJson(writePayload(act, payload));
        row.setRequestedBy(actor.username());
        row.setRequestedById(actor.accountId());
        row.setRequestedAt(LocalDateTime.now());
        row.setExpiresAt(LocalDateTime.now().plusHours(EXPIRE_HOURS));
        row.setStatus("PENDING");
        row.setMfaVerified(1);
        mapper.insert(row);

        operationLogger.log(actor, "管理员", "APPROVAL_REQUEST", "管理员", row.getTargetName(),
                "发起敏感操作复核：" + row.getSummary(),
                "action=" + act + " targetId=" + targetId,
                "未提交", "待复核");
        return toVO(row);
    }

    /**
     * 复核（批准即执行）。
     *
     * <p>执行失败不会把整张单回滚成 PENDING——那会让人反复点"批准"却不知道为什么失败。
     * 状态置 FAILED 并把原因写进 result，重新发起即可。
     */
    @Transactional
    public Map<String, Object> review(Long id, boolean approve, String remark, AdminPrincipal actor) {
        if (actor == null) throw BusinessException.unauthorized("登录状态已失效，请重新登录");
        SensitiveApproval row = mapper.selectById(id);
        if (row == null) throw BusinessException.notFound("复核单不存在");
        if (!"PENDING".equals(row.getStatus())) {
            throw BusinessException.badRequest("该复核单已处理（当前状态 " + row.getStatus() + "）");
        }
        if (row.getExpiresAt() != null && row.getExpiresAt().isBefore(LocalDateTime.now())) {
            row.setStatus("EXPIRED");
            mapper.updateById(row);
            throw BusinessException.badRequest("该复核单已过期，请重新发起");
        }
        if (row.getRequestedById() != null && row.getRequestedById().equals(actor.accountId())) {
            throw BusinessException.forbidden("不能复核自己发起的敏感操作，请由另一名管理员处理");
        }

        row.setReviewedBy(actor.username());
        row.setReviewedById(actor.accountId());
        row.setReviewedAt(LocalDateTime.now());
        row.setRemark(remark == null ? null : remark.trim());

        if (!approve) {
            row.setStatus("REJECTED");
            mapper.updateById(row);
            operationLogger.log(actor, "管理员", "APPROVAL_REVIEW", "管理员", row.getTargetName(),
                    "驳回敏感操作复核：" + row.getSummary(), "reason=" + row.getRemark(),
                    "待复核", "已驳回");
            return toVO(row);
        }

        row.setStatus("APPROVED");
        mapper.updateById(row);
        try {
            execute(row, actor);
            row.setStatus("EXECUTED");
            row.setResult(null);
        } catch (BusinessException e) {
            row.setStatus("FAILED");
            row.setResult(e.getMessage());
            log.warn("复核单 {} 执行失败：{}", id, e.getMessage());
        } catch (Exception e) {
            row.setStatus("FAILED");
            row.setResult("执行异常：" + e.getClass().getSimpleName());
            log.error("复核单 {} 执行异常", id, e);
        }
        // 执行完清掉密码密文：审批单是长期留档材料
        row.setPayloadJson(clearSecrets(row.getPayloadJson()));
        mapper.updateById(row);

        operationLogger.log(actor, "管理员", "APPROVAL_REVIEW", "管理员", row.getTargetName(),
                "复核敏感操作：" + row.getSummary() + "（" + ("EXECUTED".equals(row.getStatus()) ? "已执行" : "执行失败") + "）",
                "status=" + row.getStatus() + (row.getResult() == null ? "" : " result=" + row.getResult()),
                "待复核", "EXECUTED".equals(row.getStatus()) ? "已执行" : "执行失败");
        return toVO(row);
    }

    /** 撤回：只能撤回自己发起、且仍待处理的单 */
    @Transactional
    public void cancel(Long id, AdminPrincipal actor) {
        SensitiveApproval row = mapper.selectById(id);
        if (row == null) throw BusinessException.notFound("复核单不存在");
        if (!"PENDING".equals(row.getStatus())) {
            throw BusinessException.badRequest("该复核单已处理，不能撤回");
        }
        if (actor == null || !row.getRequestedById().equals(actor.accountId())) {
            throw BusinessException.forbidden("只能撤回自己发起的复核");
        }
        row.setStatus("REJECTED");
        row.setRemark("发起人撤回");
        row.setReviewedBy(actor.username());
        row.setReviewedById(actor.accountId());
        row.setReviewedAt(LocalDateTime.now());
        row.setPayloadJson(clearSecrets(row.getPayloadJson()));
        mapper.updateById(row);
    }

    // ------------------------------------------------------------------

    private void execute(SensitiveApproval row, AdminPrincipal approver) {
        Map<String, Object> payload = readPayload(row.getPayloadJson());
        switch (row.getAction()) {
            case "RESET_ADMIN_PWD" -> {
                String password = (String) payload.get("password");
                if (password == null || password.isBlank()) {
                    throw BusinessException.badRequest("复核单缺少新密码，请重新发起");
                }
                accountService.resetPasswordDirect(row.getTargetId(), password, approver);
            }
            case "TOGGLE_ADMIN" -> {
                boolean enabled = Boolean.TRUE.equals(payload.get("enabled"));
                accountService.toggle(row.getTargetId(), enabled);
            }
            // 复核执行器：发起时已校验过动态口令，这里不能再验一次（否则死循环）
            case "DELETE_ADMIN" -> accountService.deleteDirect(row.getTargetId());
            default -> throw BusinessException.badRequest("不支持的动作：" + row.getAction());
        }
    }

    /** 密码以密文落库；停用/启用的布尔值原样存 */
    private String writePayload(String action, Map<String, Object> payload) {
        Map<String, Object> data = new LinkedHashMap<>();
        if ("RESET_ADMIN_PWD".equals(action)) {
            Object pwd = payload == null ? null : payload.get("password");
            if (pwd == null || String.valueOf(pwd).isBlank()) {
                throw BusinessException.badRequest("请填写新密码");
            }
            data.put("password", cryptoService.encrypt(String.valueOf(pwd)));
        } else if ("TOGGLE_ADMIN".equals(action)) {
            Object enabled = payload == null ? null : payload.get("enabled");
            data.put("enabled", enabled != null && Boolean.parseBoolean(String.valueOf(enabled)));
        }
        try {
            return objectMapper.writeValueAsString(data);
        } catch (Exception e) {
            throw BusinessException.badRequest("复核参数格式不正确");
        }
    }

    private Map<String, Object> readPayload(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            Map<String, Object> data = objectMapper.readValue(json, new TypeReference<>() { });
            if (data.get("password") instanceof String cipher && !cipher.isBlank()) {
                data.put("password", cryptoService.decrypt(cipher));
            }
            return data;
        } catch (Exception e) {
            return Map.of();
        }
    }

    /** 清空密码字段，其余保留（enabled 这类不影响安全） */
    private String clearSecrets(String json) {
        Map<String, Object> data = readPayload(json);
        data.remove("password");
        try {
            return objectMapper.writeValueAsString(data);
        } catch (Exception e) {
            return "{}";
        }
    }

    private void expirePending() {
        mapper.update(null, Wrappers.<SensitiveApproval>lambdaUpdate()
                .eq(SensitiveApproval::getStatus, "PENDING")
                .lt(SensitiveApproval::getExpiresAt, LocalDateTime.now())
                .set(SensitiveApproval::getStatus, "EXPIRED"));
    }

    private Map<String, Object> toVO(SensitiveApproval row) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", row.getId());
        data.put("action", row.getAction());
        data.put("targetId", row.getTargetId());
        data.put("targetName", row.getTargetName());
        data.put("summary", row.getSummary());
        data.put("requestedBy", row.getRequestedBy());
        data.put("requestedById", row.getRequestedById());
        data.put("requestedAt", row.getRequestedAt());
        data.put("expiresAt", row.getExpiresAt());
        data.put("status", row.getStatus());
        data.put("reviewedBy", row.getReviewedBy());
        data.put("reviewedById", row.getReviewedById());
        data.put("reviewedAt", row.getReviewedAt());
        data.put("remark", row.getRemark());
        data.put("mfaVerified", row.getMfaVerified() != null && row.getMfaVerified() == 1);
        data.put("result", row.getResult());
        return data;
    }
}
