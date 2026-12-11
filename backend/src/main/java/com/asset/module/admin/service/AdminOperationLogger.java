package com.asset.module.admin.service;

import com.asset.security.AdminPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 后台操作审计（写 {@code sys_operation_log}）。
 *
 * <p>只用 JdbcTemplate 而不是完整实体：审计是「只写不改」的窄需求，
 * 为它建一套 CRUD 反而会让别人有机会调用 update/delete——日志不可篡改
 * 要靠应用层根本没有这个方法。
 *
 * <p>两点须知：
 * <ul>
 *   <li><b>写日志失败不影响业务</b>：吞掉异常并告警。宁可丢一条日志，也不让管理员的正常操作因为日志表问题全部失败；</li>
 *   <li><b>与业务同事务</b>：业务回滚时日志一并回滚，所以记的是"真正生效的操作"。
 *       若以后要求"失败也要留痕"，需要改成独立数据源或消息队列（docs/06 已登记）。</li>
 * </ul>
 *
 * <p><b>五个字段都要写全（v5.76）</b>：操作类型、对象类型、对象名、操作内容、操作前后。
 * 之前只有前三个是标配，`before_value / after_value` 一次都没写过、`detail` 常常只是重复
 * 操作名——结果日志页"操作前后"整列是空的，出的问题查不出来。
 * 新代码建议用 {@link #entry} 链式写：
 * <pre>
 * operationLogger.entry(actor, "资产", "OFFLINE_ASSET")
 *         .target(AuditTarget.ASSET, listing.getTitle())
 *         .detail("下架原因：" + reason)
 *         .diff("已上架", "已下架")
 *         .write();
 * </pre>
 */
@Component
public class AdminOperationLogger {

    private static final Logger log = LoggerFactory.getLogger(AdminOperationLogger.class);

    private final JdbcTemplate jdbcTemplate;

    public AdminOperationLogger(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void log(AdminPrincipal actor, String module, String operation, String detail) {
        write(actor, module, null, null, null, operation, detail, null, null);
    }

    /**
     * 材料查看审计（v5.65）。
     *
     * <p>为什么要单独一条：材料的"查看"和业务的"审核"是两件事。审核通过只留一条
     * REVIEW_* 日志，事后无法回答"这份身份证照片到底被谁打开过"——材料是个人信息，
     * 这恰恰是监管最常问的问题。所以凡是**下发材料地址**的接口都记一条 VIEW_MATERIAL，
     * 只记有哪几类材料，不记 URL 本身（URL 带签名、几分钟后失效，记了也没用）。
     *
     * @param kinds 逗号分隔的材料类型（身份证正面/身份证反面/营业执照/授权委托书/权属证明）
     */
    public void logMaterialView(AdminPrincipal actor, String targetType, String targetName, String kinds) {
        if (kinds == null || kinds.isBlank()) return;
        log(actor, "材料查看", "VIEW_MATERIAL", targetType, targetName,
                "查看审核材料", "materials=" + kinds,
                "未查看", "已查看（" + kinds + "，仅当次展示）");
    }

    /**
     * 带结构化字段的审计写入。
     *
     * <p>为什么要多这层：前端日志页按 {@code operation_type} 精确筛选、
     * 按 {@code target_name} 关键词搜索。只写自由文本时这两件事都做不到，
     * 只能全表拉出来在前端过滤。
     *
     * @param operationType 前端 OperationType 枚举名（如 {@code GENERATE_INVITE}）
     * @param targetType    对象类型（见 {@link AuditTarget}）
     * @param targetName    对象展示名（邀请码本身 / 账号名 / 挂牌标题）
     */
    public void log(AdminPrincipal actor, String module, String operationType,
                    String targetType, String targetName, String operation, String detail) {
        write(actor, module, operationType, targetType, targetName, operation, detail, null, null);
    }

    /** 带「操作前后」的审计写入：状态流转类操作必须用这个，否则事后只能看到结果看不到起点 */
    public void log(AdminPrincipal actor, String module, String operationType,
                    String targetType, String targetName, String operation,
                    String detail, String before, String after) {
        write(actor, module, operationType, targetType, targetName, operation, detail, before, after);
    }

    /** 链式构建一条审计：字段多的时候比 9 个位置参数更难写错 */
    public Entry entry(AdminPrincipal actor, String module, String operationType) {
        return new Entry(actor, module, operationType);
    }

    /**
     * 一条待写入的审计。
     *
     * <p>`operation`（给人看的动作）缺省时用操作类型补齐——两者本来就是一个意思，
     * 只是前者允许写得更具体（"下架资产（挂牌信息不全）"）。
     */
    public final class Entry {

        private final AdminPrincipal actor;
        private final String module;
        private final String operationType;
        private String targetType;
        private String targetName;
        private String operation;
        private String detail;
        private String before;
        private String after;

        private Entry(AdminPrincipal actor, String module, String operationType) {
            this.actor = actor;
            this.module = module;
            this.operationType = operationType;
        }

        public Entry target(String type, String name) {
            this.targetType = type;
            this.targetName = name;
            return this;
        }

        public Entry operation(String operation) {
            this.operation = operation;
            return this;
        }

        public Entry detail(String detail) {
            this.detail = detail;
            return this;
        }

        /** 状态/权限/额度这类"从什么变成什么"，两端都写人能看懂的中文 */
        public Entry diff(String before, String after) {
            this.before = before;
            this.after = after;
            return this;
        }

        public void write() {
            // 必须走外部类：内联同名方法会把 9 个参数解析到自己身上（编译期就报参数不匹配）
            AdminOperationLogger.this.write(actor, module, operationType, targetType, targetName,
                    operation == null || operation.isBlank() ? operationType : operation,
                    detail, before, after);
        }
    }

    private void write(AdminPrincipal actor, String module, String operationType,
                       String targetType, String targetName, String operation,
                       String detail, String before, String after) {
        // 类型登记检查：未登记的类型前端没有标签，会退化成原始大写文本，
        // 看起来像乱码。这里只告警不拦截——审计宁可有瑕疵也不能因为校验把业务搞挂。
        if (operationType != null && !AuditActions.ALL.contains(operationType)) {
            log.warn("未登记的操作类型：{}（请在 AuditActions 与前端 TYPE_META 同步登记）", operationType);
        }
        try {
            jdbcTemplate.update(
                    "INSERT INTO sys_operation_log (user_id, username, operator_role, module,"
                            + " operation_type, target_type, target_name, operation, params, ip, user_agent,"
                            + " domain, success, before_value, after_value)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ADMIN', 1, ?, ?)",
                    actor == null ? null : actor.accountId(),
                    actor == null ? null : actor.username(),
                    actor == null ? null : actor.adminRole(),
                    module,
                    operationType,
                    targetType,
                    targetName,
                    operation,
                    detail,
                    actor == null ? null : actor.ip(),
                    actor == null ? null : actor.userAgent(),
                    before,
                    after);
        } catch (Exception e) {
            log.warn("写操作日志失败（不影响业务）：{} - {}", operation, e.toString());
        }
    }

    /** 批量场景用：多条对象合并成一条日志时，把名字拼起来并限长 */
    public static String joinNames(List<String> names, int limit) {
        if (names == null || names.isEmpty()) return "";
        String joined = String.join("、", names);
        return joined.length() <= limit ? joined : joined.substring(0, limit) + "…";
    }
}
