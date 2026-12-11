package com.asset.module.log.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.admin.service.AuditActions;
import com.asset.module.log.dto.OperationLogVO;
import com.asset.security.AdminPrincipal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 操作日志查询、导出与**按期清理**。
 *
 * <p>用 JdbcTemplate 而不是实体 + Mapper：审计表是「只写不改」的窄用途，
 * 建一套 CRUD 反而给了别人调用 update/delete 的机会。
 *
 * <p><b>清理为什么要绕存储过程</b>：`asset_app` 在审计表上只有 `SELECT/INSERT`
 * （见 `db/grants.sql`），这是"账本不能由被审计的应用自己改"的硬约束。
 * 日志会无限增长必须能清，所以把删除封进 `sp_purge_operation_log`（DEFINER 权限）：
 * 应用只有 EXECUTE，**删不了任意行**——只能删「早于某个截止点」的记录，
 * 而且 `PURGE_LOGS` 类型的记录被写死在条件里永不删除，清理动作本身可追溯。
 *
 * <p>三个口径必须说清：
 * <ul>
 *   <li>{@code detail} 优先取 {@code params}（真正的操作细节），为空才退回 {@code operation} 摘要；</li>
 *   <li>{@code type} 优先取 {@code operation_type}，历史行为空时退回 {@code operation}，
 *       否则老日志在按类型筛选时永远查不到；</li>
 *   <li>分页在数据库做，导出按当前筛选条件走（不分页），但**硬上限 5000 条**，
 *       避免一次导出把内存撑爆。</li>
 * </ul>
 */
@Service
public class AdminLogService {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_PAGE_SIZE = 200;
    private static final int MAX_EXPORT = 5000;

    /**
     * 老日志的展示补齐表（v5.77）。
     *
     * <p>早期用的是三参数 `log()`，只写了 `operation` 自由文本，`operation_type / target_type /
     * before_value / after_value` 全是空的。**不改库里的审计数据**，这里只在读取时按类型补出
     * 可读的对象类型、对象名与前后值——历史记录保持原样，页面不再出现整列「—」。
     *
     * <p>键同时兼容类型码和当年的中文自由文本（如「查看完整手机号」）。
     */
    private static final Map<String, String> TYPE_TARGET = Map.ofEntries(
            Map.entry("REVEAL", "账号"),
            Map.entry("查看完整手机号", "账号"),
            Map.entry("查看完整身份证号", "账号"),
            Map.entry("VIEW_MATERIAL", "账号"),
            Map.entry("RESET_ADMIN_PWD", "管理员"),
            Map.entry("重置管理员密码", "管理员"),
            Map.entry("DELETE_ADMIN", "管理员"),
            Map.entry("CREATE_ADMIN", "管理员"),
            Map.entry("TOGGLE_ADMIN", "管理员"),
            Map.entry("FORCE_DISABLE_ADMIN", "管理员"),
            Map.entry("MFA_BIND", "管理员"),
            Map.entry("MFA_UNBIND", "管理员"),
            Map.entry("MFA_RECOVERY_REGENERATE", "管理员"),
            Map.entry("MFA_RECOVERY_USED", "管理员"),
            Map.entry("REVOKE_SESSION", "会话"),
            Map.entry("BAN", "账号"),
            Map.entry("UNBAN", "账号"),
            Map.entry("REVIEW_UNBAN", "账号"),
            Map.entry("SEND_MESSAGE", "账号"),
            Map.entry("ADMIN_NOTICE", "协同消息"),
            Map.entry("APPROVAL_REQUEST", "管理员"),
            Map.entry("APPROVAL_REVIEW", "管理员"),
            Map.entry("RECOVERY_CODE", "管理员"),
            Map.entry("RECOVER_SYSTEM", "管理员"),
            Map.entry("BATCH_ASSET", "资产"),
            Map.entry("DEAL_ASSET", "资产"),
            Map.entry("PURGE_ASSET", "资产"),
            Map.entry("REMIND_REVIEW", "资产"),
            Map.entry("GENERATE_INVITE", "邀请码"),
            Map.entry("VOID_INVITE", "邀请码"),
            Map.entry("DELETE_INVITE", "邀请码"),
            Map.entry("JOB_RUN", "定时任务"),
            Map.entry("REGION_IMPORT", "行政区划"),
            Map.entry("REVIEW_ENTERPRISE", "企业"),
            Map.entry("REVIEW_IDENTITY", "账号"),
            Map.entry("SECURITY_POLICY", "系统"));

    /** 前后值补齐：只补语义确定的类型，其它类型仍显示「—」，不编造事实 */
    private static final Map<String, String[]> TYPE_DIFF = Map.ofEntries(
            Map.entry("REVEAL", new String[]{"列表脱敏展示", "当次明文可见"}),
            Map.entry("查看完整手机号", new String[]{"列表脱敏展示", "当次明文可见"}),
            Map.entry("查看完整身份证号", new String[]{"列表脱敏展示", "当次明文可见"}),
            Map.entry("VIEW_MATERIAL", new String[]{"未查看", "已查看（留痕）"}),
            Map.entry("RESET_ADMIN_PWD", new String[]{"原密码可用", "新密码生效 / 旧 token 失效"}),
            Map.entry("重置管理员密码", new String[]{"原密码可用", "新密码生效 / 旧 token 失效"}),
            Map.entry("DELETE_ADMIN", new String[]{"启用中", "已删除（无法登录）"}),
            Map.entry("MFA_RECOVERY_USED", new String[]{"恢复码未使用", "恢复码已作废"}),
            Map.entry("MFA_BIND", new String[]{"未绑定", "已绑定"}),
            Map.entry("MFA_UNBIND", new String[]{"已绑定", "未绑定"}),
            Map.entry("REVOKE_SESSION", new String[]{"会话有效", "会话已吊销"}),
            Map.entry("MFA_RECOVERY_REGENERATE", new String[]{"原恢复码有效", "旧码作废 / 新码已生成"}),
            Map.entry("ADMIN_NOTICE", new String[]{"未发送", "已送达"}),
            Map.entry("SEND_MESSAGE", new String[]{"未发送", "已送达"}),
            Map.entry("APPROVAL_REQUEST", new String[]{"未提交", "待复核"}),
            Map.entry("APPROVAL_REVIEW", new String[]{"待复核", "已处理"}),
            Map.entry("FORCE_DISABLE_ADMIN", new String[]{"启用中", "已停用"}),
            Map.entry("BATCH_ASSET", new String[]{"原状态", "已移入回收站"}),
            Map.entry("DEAL_ASSET", new String[]{"在售 / 已锁定", "已成交"}),
            Map.entry("DELETE_INVITE", new String[]{"存在", "已删除"}),
            Map.entry("GENERATE_INVITE", new String[]{"未生成", "已生成"}),
            Map.entry("JOB_RUN", new String[]{"待执行", "本轮已执行"}),
            Map.entry("PURGE_ASSET", new String[]{"回收站", "已彻底删除"}),
            Map.entry("RECOVERY_CODE", new String[]{"无有效恢复码", "已生成"}),
            Map.entry("RECOVER_SYSTEM", new String[]{"密码不可用", "密码已重置"}),
            Map.entry("REGION_IMPORT", new String[]{"导入前", "导入完成"}),
            Map.entry("REMIND_REVIEW", new String[]{"待提交审核", "已督促"}),
            Map.entry("REVIEW_ENTERPRISE", new String[]{"待审核", "已处理"}),
            Map.entry("REVIEW_IDENTITY", new String[]{"待审核", "已处理"}),
            Map.entry("SECURITY_POLICY", new String[]{"修改前", "修改后"}),
            Map.entry("VOID_INVITE", new String[]{"未使用", "已作废"}));

    /** 从「账号：xxx」这类自由文本里抠出对象名（老日志 target_name 为空时兜底） */
    private static final Pattern OLD_TARGET_NAME = Pattern.compile("(?:账号|管理员|用户)\s*[:：]\s*([^\s，,）)、]+)");

    /** 清理记录的类型名：这条永不被删，用来证明"什么时候、删了哪一段、删了多少" */
    public static final String PURGE_TYPE = "PURGE_LOGS";

    private final JdbcTemplate jdbc;
    private final AdminOperationLogger operationLogger;
    private final int minRetentionDays;

    public AdminLogService(JdbcTemplate jdbc,
                           AdminOperationLogger operationLogger,
                           @Value("${app.audit.min-retention-days:7}") int minRetentionDays) {
        this.jdbc = jdbc;
        this.operationLogger = operationLogger;
        this.minRetentionDays = Math.max(0, minRetentionDays);
    }

    /** 清理预览：命中多少条、总共多少条、最早能清到哪一天 */
    public PurgePreview preview(String before, String type) {
        LocalDateTime cutoff = parseCutoff(before);
        long matched = countBefore(cutoff, type);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM sys_operation_log", Long.class);
        return new PurgePreview(matched, total == null ? 0 : total,
                cutoffOf(minRetentionDays).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")),
                cutoff.format(FMT), minRetentionDays);
    }

    /**
     * 按截止时间清理日志（仅系统管理员，鉴权在 Controller）。
     *
     * <p>顺序刻意是「先留痕、再删」：清理记录写入后 `created_at = now`，
     * 一定晚于截止点，所以本次删除碰不到它。
     */
    public PurgeResult purge(AdminPrincipal actor, String before, String type) {
        LocalDateTime cutoff = parseCutoff(before);
        long matched = countBefore(cutoff, type);
        if (matched <= 0) {
            return new PurgeResult(0, 0);
        }
        String typeLabel = (type == null || type.isBlank()) ? "全部类型" : type.trim();
        operationLogger.log(actor, "操作日志", PURGE_TYPE, "操作日志",
                cutoff.format(FMT) + " 之前",
                "清理操作日志", "type=" + typeLabel + "; matched=" + matched,
                "清理前 " + matched + " 条命中", "已删除 " + matched + " 条（清理记录保留）");

        // 走 DEFINER 存储过程：应用账号本身没有 DELETE 权限，删不了指定 id
        Integer deleted = jdbc.queryForObject("CALL sp_purge_operation_log(?, ?)",
                Integer.class, cutoff, type == null ? "" : type.trim());
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM sys_operation_log", Long.class);
        return new PurgeResult(deleted == null ? 0 : deleted, total == null ? 0 : total);
    }

    /** 分页查询 */
    public PageResult page(String domain, String type, String keyword,
                           String from, String to, Integer page, Integer size) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        appendFilters(where, args, domain, type, keyword, from, to);

        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM sys_operation_log" + where,
                Long.class, args.toArray());
        int p = page == null || page < 1 ? 1 : page;
        int s = size == null || size < 1 ? 20 : Math.min(size, MAX_PAGE_SIZE);

        args.add(s);
        args.add((p - 1) * s);
        List<OperationLogVO> rows = jdbc.query(
                selectColumns() + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                this::mapRow, args.toArray());
        return new PageResult(rows, total == null ? 0 : total, p, s);
    }

    /** 导出：不分页，但封顶 */
    public ExportResult export(String domain, String type, String keyword, String from, String to) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        appendFilters(where, args, domain, type, keyword, from, to);
        List<OperationLogVO> rows = jdbc.query(
                selectColumns() + where + " ORDER BY id DESC LIMIT " + MAX_EXPORT,
                this::mapRow, args.toArray());

        StringBuilder csv = new StringBuilder();
        // BOM：Excel 直接双击打开时按 UTF-8 识别，否则中文全变乱码
        csv.append('\uFEFF');
        csv.append("时间,日志域,操作类型,操作人,层级,对象类型,对象名称,详情,操作前,操作后,结果,失败原因,IP,UA\n");
        for (OperationLogVO r : rows) {
            csv.append(cell(r.createdAt())).append(',')
                    .append(cell("USER".equals(r.domain()) ? "前台" : "后台")).append(',')
                    .append(cell(r.type())).append(',')
                    .append(cell(r.operator())).append(',')
                    .append(cell(r.operatorRole())).append(',')
                    .append(cell(r.targetType())).append(',')
                    .append(cell(r.targetName())).append(',')
                    .append(cell(r.detail())).append(',')
                    .append(cell(r.before())).append(',')
                    .append(cell(r.after())).append(',')
                    .append(cell(r.success() ? "成功" : "失败")).append(',')
                    .append(cell(r.errorMsg())).append(',')
                    .append(cell(r.ip())).append(',')
                    .append(cell(r.ua())).append('\n');
        }
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"));
        String name = "操作日志-" + ("USER".equals(domain) ? "前台" : "后台") + "-" + stamp + ".csv";
        return new ExportResult(name, csv.toString(), rows.size());
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    /**
     * 解析并校验截止时间。
     *
     * <p>三条硬规则，缺一条都可能变成事故：
     * <ol>
     *   <li>必填——没有"全删"这个选项，最少也要给一个时间点；</li>
     *   <li>不能晚于（今天 - 保留天数），避免有人把"刚出的问题"那几天的记录先清掉；</li>
     *   <li>将来时间直接拒绝（否则一次误操作等于清空全表）。</li>
     * </ol>
     */
    private LocalDateTime parseCutoff(String before) {
        if (before == null || before.isBlank()) {
            throw BusinessException.badRequest("请指定清理截止时间（只能清理某个时间点之前的日志）");
        }
        String text = before.trim();
        LocalDateTime cutoff;
        try {
            cutoff = text.length() <= 10
                    ? LocalDate.parse(text).atStartOfDay()
                    : LocalDateTime.parse(text.replace(' ', 'T'));
        } catch (Exception e) {
            throw BusinessException.badRequest("截止时间格式不正确，应为 yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss");
        }
        LocalDateTime earliest = cutoffOf(minRetentionDays);
        if (cutoff.isAfter(earliest)) {
            throw BusinessException.badRequest("为保留追溯能力，最近 "
                    + minRetentionDays + " 天的日志不可清理（最早可清理至 "
                    + earliest.format(FMT) + "）");
        }
        return cutoff;
    }

    private LocalDateTime cutoffOf(int days) {
        return LocalDateTime.now().minusDays(days);
    }

    /** 与存储过程保持完全一致的命中条件，预览数才对得上 */
    private long countBefore(LocalDateTime cutoff, String type) {
        StringBuilder sql = new StringBuilder(
                "SELECT COUNT(*) FROM sys_operation_log WHERE created_at < ?"
                        + " AND (operation_type IS NULL OR operation_type <> ?)");
        List<Object> args = new ArrayList<>();
        args.add(cutoff);
        args.add(PURGE_TYPE);
        if (type != null && !type.isBlank()) {
            sql.append(" AND (operation_type = ? OR operation = ?)");
            args.add(type.trim());
            args.add(type.trim());
        }
        Long n = jdbc.queryForObject(sql.toString(), Long.class, args.toArray());
        return n == null ? 0 : n;
    }

    private String selectColumns() {
        return "SELECT id, domain, operation_type, operation, target_type, target_name,"
                + " params, username, operator_role, ip, user_agent, before_value, after_value,"
                + " success, error_msg, created_at"
                + " FROM sys_operation_log";
    }

    private void appendFilters(StringBuilder where, List<Object> args,
                               String domain, String type, String keyword,
                               String from, String to) {
        if (domain != null && !domain.isBlank()) {
            where.append(" AND domain = ?");
            args.add(domain.trim().toUpperCase());
        }
        if (type != null && !type.isBlank()) {
            // 历史行 operation_type 可能为空，类型只是写在 operation 里
            where.append(" AND (operation_type = ? OR operation = ?)");
            args.add(type.trim());
            args.add(type.trim());
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = "%" + keyword.trim() + "%";
            where.append(" AND (target_name LIKE ? OR params LIKE ? OR username LIKE ? OR operation LIKE ?)");
            args.add(kw);
            args.add(kw);
            args.add(kw);
            args.add(kw);
        }
        if (from != null && !from.isBlank()) {
            where.append(" AND created_at >= ?");
            args.add(from.trim());
        }
        if (to != null && !to.isBlank()) {
            where.append(" AND created_at <= ?");
            args.add(to.trim());
        }
    }

    private OperationLogVO mapRow(java.sql.ResultSet rs, int index) throws java.sql.SQLException {
        String type = rs.getString("operation_type");
        if (type == null || type.isBlank()) type = rs.getString("operation");
        String successText = rs.getString("success");
        // TINYINT(1) 在 JDBC 里可能返回 "0"/"1"，也可能已经是 Boolean
        boolean success = !"0".equals(successText) && !"false".equalsIgnoreCase(successText);
        // 「操作内容」= 人话动作 + 结构化参数。
        // 以前 params 非空就只显示 params，于是页面上出现一堆 `mfa=verified` / `count=8`
        // 这种只有程序看得懂的碎片，而"到底做了什么"那句话被丢掉了。
        String operationText = rs.getString("operation");
        String params = rs.getString("params");
        String rawType = rs.getString("operation_type");
        // v5.106 早期的失败日志把「权限码」写进 type（ASSET / USER / ADMIN），
        // 日志页只能显示大写串。这里按 operation 里的真实动作归一化，不动库里的历史数据。
        String deniedAction = (!success && operationText != null && operationText.startsWith("尝试"))
                ? operationText.substring(2) : null;
        if (deniedAction != null) {
            type = AuditActions.typeOfAction(deniedAction);
        }
        // Entry 缺省会把 operation 填成类型码，这种"人话"其实是重复的类型名，不能再拼一次
        boolean operationIsTypeCode = operationText != null && operationText.equals(rawType);
        String detail;
        if (params != null && !params.isBlank()) {
            detail = (operationText == null || operationText.isBlank() || operationIsTypeCode
                    || operationText.equals(params))
                    ? params : operationText + "（" + params + "）";
        } else {
            detail = operationText == null ? "" : operationText;
        }
        java.sql.Timestamp created = rs.getTimestamp("created_at");
        String domain = rs.getString("domain");

        String targetType = rs.getString("target_type");
        if (deniedAction != null) {
            // 失败日志的对象类型一律按真实动作重算：早期版本把敏感读写成「账号」，
            // 把写操作写成「接口」，都不利于审计阅读。
            targetType = AuditActions.targetTypeOfAction(deniedAction);
        } else if (targetType == null || targetType.isBlank()) {
            targetType = TYPE_TARGET.getOrDefault(type, "");
        }
        String targetName = rs.getString("target_name");
        if (targetName == null || targetName.isBlank()) {
            Matcher m = OLD_TARGET_NAME.matcher(detail == null ? "" : detail);
            targetName = m.find() ? m.group(1) : (rs.getString("username") == null ? "" : rs.getString("username"));
        }
        // 对象名只给一个裸值太容易混（「1 个」「SCHEDULE」「广州公司」），一律补类型前缀；
        // 账号 / 管理员用 @ 提示这是账号名，其它类型用空格。
        if (!targetName.isBlank() && !targetType.isBlank() && !targetName.startsWith(targetType)) {
            targetName = targetType + ("账号".equals(targetType) || "管理员".equals(targetType)
                    ? " @" : " ") + targetName;
        }

        String before = rs.getString("before_value");
        String after = rs.getString("after_value");
        String[] fallback = TYPE_DIFF.get(type);
        if ((before == null || before.isBlank()) && fallback != null) before = fallback[0];
        if ((after == null || after.isBlank()) && fallback != null) after = fallback[1];

        return new OperationLogVO(
                rs.getLong("id"),
                type,
                domain == null || domain.isBlank() ? "ADMIN" : domain,
                targetType,
                targetName,
                detail,
                rs.getString("username"),
                rs.getString("operator_role"),
                rs.getString("ip"),
                rs.getString("user_agent"),
                before,
                after,
                success,
                rs.getString("error_msg"),
                true,
                created == null ? "" : created.toLocalDateTime().format(FMT));
    }

    /** CSV 单元格转义：含逗号/引号/换行的字段必须加引号，内部引号翻倍 */
    private static String cell(String value) {
        if (value == null) return "";
        String v = value.replace("\r", " ").replace("\n", " ");
        if (v.contains(",") || v.contains("\"") || v.contains(" ")) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }

    public record PageResult(List<OperationLogVO> list, long total, int page, int size) {
    }

    public record ExportResult(String filename, String content, int count) {
    }

    /** 清理预览：命中数 / 总数 / 最早可清理时间 / 当前截止点 / 最少保留天数 */
    public record PurgePreview(long matched, long total, String earliestAllowed,
                               String cutoff, int minRetentionDays) {
    }

    /** 清理结果：实际删除条数 / 清理后总数 */
    public record PurgeResult(long deleted, long total) {
    }
}
