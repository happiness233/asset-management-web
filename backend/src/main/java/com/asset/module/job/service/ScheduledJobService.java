package com.asset.module.job.service;

import com.asset.common.cache.DistributedLock;
import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.consign.service.ConsignmentService;
import com.asset.module.file.service.FileCleanupService;
import com.asset.module.lock.service.LockService;
import com.asset.module.feature.service.MaintenanceService;
import com.asset.module.notice.service.AdminNoticeService;
import com.asset.module.portal.service.AdminListingService;
import com.asset.module.usercenter.service.MyReminderService;
import com.asset.security.AdminPrincipal;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * 定时清理总入口：把散落在各处的「惰性清理」收成一个可观测、可开关、可手动触发的批处理。
 *
 * <p>五个 job 的口径：
 * <ol>
 *   <li><b>consignmentExpired</b>：委托撤回满 3 天未再提交 → 软删除并发站内信（复用原有惰性方法）；</li>
 *   <li><b>trashExpired</b>：回收站超过保留期 → 物理删除（只删 listing 行）；</li>
 *   <li><b>lockExpired</b>：锁定超过 24 小时 → 回到在售并通知锁定人（复用 {@code LockService.expireAll}）；</li>
 *   <li><b>permissionExpired</b>：临时授权到期 → <b>只读统计</b>。权限是否生效本来就在
 *       {@code AdminPrincipal.permissionExpired()} 里实时判定，不需要改库；这个 job 只负责
 *       把"当前有多少已过期授权"暴露出来，避免没人察觉；</li>
 *   <li><b>auctionReminder</b>：法拍开拍前 3 天 → 全局补推订阅提醒（原先进应用才推）；</li>
 *   <li><b>orphanFiles</b>：磁盘上存在但 {@code sys_upload_file} 没有元数据的文件 → 超过 24 小时后删除。</li>
 *   <li><b>adminNoticeExpired</b>：协同消息超过保留期（默认 30 天）且已被读过 → 物理删除本体与已读关联；
 *       完全没人读的保留（可能还有人在等这条待办）；待办事实源在业务模块，删通知不影响处理。</li>
 * </ol>
 *
 * <p><b>三条工程约束</b>：
 * <ul>
 *   <li>一个 job 抛异常**不影响其余 job**，每个单独 try/catch；</li>
 *   <li>所有 job 幂等（条件更新 / 软删除 / 已推送打标），重复执行不产生重复数据；</li>
 *   <li>审计只在「有实际处理或出错」时写一条汇总，不能每 5 分钟往日志表灌 5 条空记录。</li>
 * </ul>
 */
@Service
public class ScheduledJobService {

    private static final Logger log = LoggerFactory.getLogger(ScheduledJobService.class);
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final AdminPrincipal SYSTEM_ACTOR = new AdminPrincipal(
            null, "系统任务", "SYSTEM", Set.of(), null, false, null, null, null);

    public static final List<String> JOB_NAMES = List.of(
            "consignmentExpired", "trashExpired", "lockExpired", "permissionExpired",
            "auctionReminder", "orphanFiles", "featureRestore", "adminNoticeExpired", "maintenanceWindow");

    private final ConsignmentService consignmentService;
    private final LockService lockService;
    private final AdminListingService listingService;
    private final MyReminderService reminderService;
    private final FileCleanupService fileCleanupService;
    private final AdminNoticeService adminNoticeService;
    private final com.asset.module.feature.service.FeatureSwitchService featureSwitchService;
    private final MaintenanceService maintenanceService;
    private final SysUserMapper userMapper;
    private final AdminOperationLogger operationLogger;
    private final DistributedLock distributedLock;

    @Value("${app.jobs.enabled:true}")
    private boolean enabled;
    @Value("${app.jobs.cron:0 */5 * * * *}")
    private String cron;
    @Value("${app.jobs.consignment-expired:true}")
    private boolean consignmentEnabled;
    @Value("${app.jobs.trash-expired:true}")
    private boolean trashEnabled;
    @Value("${app.jobs.lock-expired:true}")
    private boolean lockEnabled;
    @Value("${app.jobs.permission-expired:true}")
    private boolean permissionEnabled;
    @Value("${app.jobs.auction-reminder:true}")
    private boolean reminderEnabled;
    @Value("${app.jobs.orphan-files:true}")
    private boolean orphanFilesEnabled;
    @Value("${app.jobs.feature-restore:true}")
    private boolean featureRestoreEnabled;
    @Value("${app.jobs.admin-notice-expired:true}")
    private boolean adminNoticeEnabled;
    @Value("${app.jobs.maintenance-window:true}")
    private boolean maintenanceWindowEnabled;
    @Value("${app.jobs.trash-retention-days:30}")
    private int trashRetentionDays;
    @Value("${app.jobs.admin-notice-retention-days:30}")
    private int adminNoticeRetentionDays;

    private final AtomicReference<Map<String, Object>> lastRun = new AtomicReference<>();

    public ScheduledJobService(ConsignmentService consignmentService,
                               LockService lockService,
                               AdminListingService listingService,
                               MyReminderService reminderService,
                               FileCleanupService fileCleanupService,
                               AdminNoticeService adminNoticeService,
                               com.asset.module.feature.service.FeatureSwitchService featureSwitchService,
                               MaintenanceService maintenanceService,
                               SysUserMapper userMapper,
                               AdminOperationLogger operationLogger,
                               DistributedLock distributedLock) {
        this.consignmentService = consignmentService;
        this.lockService = lockService;
        this.listingService = listingService;
        this.reminderService = reminderService;
        this.fileCleanupService = fileCleanupService;
        this.adminNoticeService = adminNoticeService;
        this.featureSwitchService = featureSwitchService;
        this.maintenanceService = maintenanceService;
        this.userMapper = userMapper;
        this.operationLogger = operationLogger;
        this.distributedLock = distributedLock;
    }

    @Scheduled(cron = "${app.jobs.cron:0 */5 * * * *}")
    public void scheduled() {
        if (!enabled) return;
        runAll("SCHEDULE");
    }

    /**
     * 跑一轮全部 job（也供手动触发接口使用）。
     *
     * <p>外面套一层跨实例锁：多台机器各自按 cron 触发，虽然 job 都幂等，但同时跑会
     * 重复扫表、重复发提醒。锁拿不到就直接跳过——**不是失败**，返回体里标了 `skipped`。
     * TTL 10 分钟远大于实际耗时（秒级），进程崩溃也能自动释放。
     */
    public Map<String, Object> runAll(String trigger) {
        return distributedLock.tryRun("job:all", Duration.ofMinutes(10), () -> doRunAll(trigger))
                .orElseGet(() -> skipped(trigger));
    }

    private Map<String, Object> skipped(String trigger) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("trigger", trigger);
        summary.put("at", LocalDateTime.now().format(FMT));
        summary.put("costMs", 0);
        summary.put("totalCount", 0);
        summary.put("skipped", true);
        summary.put("reason", "另一实例正在执行本轮任务");
        summary.put("jobs", List.of());
        log.info("定时清理跳过 trigger={}：另一实例持有锁", trigger);
        return summary;
    }

    private Map<String, Object> doRunAll(String trigger) {
        long start = System.currentTimeMillis();
        List<JobResult> results = new ArrayList<>(JOB_NAMES.size());
        results.add(run("consignmentExpired", consignmentEnabled,
                consignmentService::cleanupExpiredWithdrawn));
        results.add(run("trashExpired", trashEnabled,
                () -> listingService.purgeExpiredTrash(trashRetentionDays, SYSTEM_ACTOR)));
        results.add(run("lockExpired", lockEnabled, lockService::expireAll));
        results.add(run("permissionExpired", permissionEnabled, this::countExpiredPermissions));
        results.add(run("auctionReminder", reminderEnabled, reminderService::dispatchAll));
        results.add(run("orphanFiles", orphanFilesEnabled, fileCleanupService::cleanupOrphans));
        // 功能开关的"预计恢复日"到点自动恢复；没设 eta 的（长期停用）不动
        results.add(run("featureRestore", featureRestoreEnabled, featureSwitchService::restoreExpired));
        // 协同消息：超期且已读的通知物理删除，连带清已读关联，避免无限堆积
        results.add(run("adminNoticeExpired", adminNoticeEnabled,
                () -> adminNoticeService.purgeExpired(adminNoticeRetentionDays)));
        // 站点维护时段：到 window_start 自动开、到 window_end 自动关（配置过时段才动作）
        results.add(run("maintenanceWindow", maintenanceWindowEnabled,
                () -> maintenanceService.applyWindow() ? 1 : 0));

        // permissionExpired 是只读观测值（每次都返回同样的数量），不算「本轮处理数」，
        // 否则空跑也会因为一个过期授权每 5 分钟写一条审计，日志表会被刷屏
        long totalCount = results.stream()
                .filter(r -> !"permissionExpired".equals(r.name()))
                .mapToLong(JobResult::count).sum();
        boolean hasError = results.stream().anyMatch(r -> r.error() != null);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("trigger", trigger);
        summary.put("at", LocalDateTime.now().format(FMT));
        summary.put("costMs", System.currentTimeMillis() - start);
        summary.put("totalCount", totalCount);
        summary.put("jobs", results);
        lastRun.set(summary);

        // 只在有变化或出错时写审计，避免空跑刷屏
        if (totalCount > 0 || hasError) {
            String detail = results.stream()
                    .map(r -> r.name() + "=" + (r.error() == null ? r.count() : "ERROR"))
                    .reduce((a, b) -> a + ", " + b).orElse("");
            operationLogger.log(SYSTEM_ACTOR, "系统", "JOB_RUN", "定时任务", trigger,
                    "执行定时清理", detail,
                    "待执行", "本轮已执行");
        }
        log.info("定时清理完成 trigger={} cost={}ms detail={}", trigger, summary.get("costMs"),
                results.stream().map(r -> r.name() + "=" + r.count()).toList());
        return summary;
    }

    /** 只跑一个 job（排障用，不用等下一个 cron） */
    public Map<String, Object> runOne(String name, String trigger) {
        if (!JOB_NAMES.contains(name)) {
            throw BusinessException.badRequest("未知的定时任务：" + name + "，可用值 " + JOB_NAMES);
        }
        long start = System.currentTimeMillis();
        JobResult result = switch (name) {
            case "consignmentExpired" -> run(name, true, consignmentService::cleanupExpiredWithdrawn);
            case "trashExpired" -> run(name, true,
                    () -> listingService.purgeExpiredTrash(trashRetentionDays, SYSTEM_ACTOR));
            case "lockExpired" -> run(name, true, lockService::expireAll);
            case "permissionExpired" -> run(name, true, this::countExpiredPermissions);
            case "orphanFiles" -> run(name, true, fileCleanupService::cleanupOrphans);
            case "featureRestore" -> run(name, true, featureSwitchService::restoreExpired);
            case "adminNoticeExpired" -> run(name, true,
                    () -> adminNoticeService.purgeExpired(adminNoticeRetentionDays));
            case "maintenanceWindow" -> run(name, true, () -> maintenanceService.applyWindow() ? 1 : 0);
            default -> run(name, true, reminderService::dispatchAll);
        };
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("trigger", trigger);
        summary.put("at", LocalDateTime.now().format(FMT));
        summary.put("costMs", System.currentTimeMillis() - start);
        summary.put("totalCount", result.count());
        summary.put("jobs", List.of(result));
        return summary;
    }

    /** 当前配置与上一轮执行摘要 */
    public Map<String, Object> status() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", enabled);
        data.put("cron", cron);
        data.put("trashRetentionDays", trashRetentionDays);
        data.put("adminNoticeRetentionDays", adminNoticeRetentionDays);
        Map<String, Boolean> flags = new LinkedHashMap<>();
        flags.put("consignmentExpired", consignmentEnabled);
        flags.put("trashExpired", trashEnabled);
        flags.put("lockExpired", lockEnabled);
        flags.put("permissionExpired", permissionEnabled);
        flags.put("auctionReminder", reminderEnabled);
        flags.put("orphanFiles", orphanFilesEnabled);
        flags.put("featureRestore", featureRestoreEnabled);
        flags.put("adminNoticeExpired", adminNoticeEnabled);
        data.put("jobs", flags);
        data.put("jobNames", JOB_NAMES);
        data.put("lastRun", lastRun.get());
        return data;
    }

    // ------------------------------------------------------------------
    //  内部
    // ------------------------------------------------------------------

    private JobResult run(String name, boolean jobEnabled, Supplier<Integer> task) {
        if (!jobEnabled) return new JobResult(name, false, 0, 0L, null);
        long start = System.currentTimeMillis();
        try {
            int count = task.get();
            return new JobResult(name, true, count, System.currentTimeMillis() - start, null);
        } catch (Exception e) {
            log.error("定时任务 {} 执行失败（不影响其他任务）", name, e);
            return new JobResult(name, true, 0, System.currentTimeMillis() - start, e.toString());
        }
    }

    /**
     * 临时授权到期：只读统计，不改数据。
     *
     * <p>生效判定是每次请求现算的（{@link AdminPrincipal#effectivePermissions()}），
     * 到期即自动无权限；把 permissions_json 清空反而会丢掉"曾经授过什么权限"的线索。
     * 返回值表示"发现多少个已过期授权"，供日志与运维察觉。
     */
    private int countExpiredPermissions() {
        Long count = userMapper.selectCount(Wrappers.<SysUser>lambdaQuery()
                .isNotNull(SysUser::getPermissionExpireAt)
                .lt(SysUser::getPermissionExpireAt, LocalDateTime.now()));
        return count == null ? 0 : count.intValue();
    }

    /** 单个 job 的执行结果 */
    public record JobResult(String name, boolean enabled, int count, long costMs, String error) {
    }
}
