package com.asset.module.feature.service;

import com.asset.common.cache.CacheStore;
import com.asset.common.exception.BusinessException;
import com.asset.module.feature.dto.FeatureDtos;
import com.asset.module.feature.entity.FeatureSwitch;
import com.asset.module.feature.mapper.FeatureSwitchMapper;
import com.asset.security.AdminPrincipal;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Duration;
import java.time.format.DateTimeFormatter;

/**
 * 站点维护（独立于功能开关）。
 *
 * <p>为什么从 FeatureCatalog 拆出来：通用功能开关是"ON=功能可用、OFF=停用"，
 * 而站点维护是"开启=全站不可用"——语义正好相反。混在一起会让管理页措辞别扭，
 * 代码里也得到处写例外判断。这里对外只暴露 {@code enabled / reason / eta / 时段}。
 *
 * <p>存储复用 sys_feature_switch 的 SITE_MAINTENANCE 行（state ON=维护中、OFF=正常），
 * 不与通用开关共享语义与缓存。维护时段由定时任务到点自动开关；人工操作会清空时段
 * （人工接管优先），避免"我关了维护但定时任务又给开了"。
 */
@Service
public class MaintenanceService {

    private static final Logger log = LoggerFactory.getLogger(MaintenanceService.class);
    static final String CODE = "SITE_MAINTENANCE";
    private static final String CACHE_KEY = "site:maintenance";
    /** 通用功能开关的缓存 key：站点准入关停也影响维护态，改维护配置时一并失效 */
    private static final String FEATURE_CACHE_KEY = "feature:states";
    private static final Duration TTL = Duration.ofSeconds(5);
    private static final DateTimeFormatter DTF = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final FeatureSwitchMapper mapper;
    private final CacheStore cache;

    public MaintenanceService(FeatureSwitchMapper mapper, CacheStore cache) {
        this.mapper = mapper;
        this.cache = cache;
    }

    /**
     * 是否维护中：默认 false（没配过就是正常开放，绝不默认全站维护把自己锁门外）。
     *
     * <p>配了维护时段时按当前时间实时判定——到点立即生效、结束立即恢复，
     * 不受定时任务 5 分钟粒度影响（cron 只在整 5 分跑，最早的实现"设 19:09 却 19:10 才开、
     * 19:11 该结束却 19:15 才关"）。无时段时才看库里的 state（人工开关）。
     */
    public boolean enabled() {
        return effectiveOn(row(), LocalDateTime.now());
    }

    /** 对外状态：原因 / 预计恢复 / 维护时段（维护中与否同样按时段实时判定） */
    public FeatureDtos.MaintenanceVO state() {
        FeatureSwitch row = row();
        return toVO(row, effectiveOn(row, LocalDateTime.now()));
    }

    /**
     * 某行此刻是否处于维护中。
     * 完整时段：now ∈ [start, end) → true；否则按库里 state（人工开/关）。
     */
    private static boolean effectiveOn(FeatureSwitch row, LocalDateTime now) {
        if (row == null) return false;
        if (row.getWindowStart() != null && row.getWindowEnd() != null) {
            return !now.isBefore(row.getWindowStart()) && now.isBefore(row.getWindowEnd());
        }
        return "ON".equalsIgnoreCase(row.getState());
    }

    /** 父级站点准入被关也会导致全站维护，这里给出原因（没写就空，前端有通用文案） */
    public FeatureDtos.MaintenanceVO stateWithAccess(FeatureSwitch accessRow) {
        FeatureDtos.MaintenanceVO own = state();
        if (own.enabled() || accessRow == null) return own;
        return new FeatureDtos.MaintenanceVO(true, accessRow.getReason(), accessRow.getEta(), null, null);
    }

    /**
     * 人工设置维护（开启/关闭/改原因/改预计恢复）。
     *
     * <p>时段按请求原样写回：传空（如手动开启、关闭）即清空时段——人工接管优先，
     * 避免定时任务随后自动覆盖人工决定；传了合法时段（如维护中改预计恢复时间）
     * 则保留，否则定时开启的维护会在改一次预计恢复后失去时段、再也不会自动关闭。
     * 想纯设自动开关就走 updateWindow。
     */
    @Transactional
    public void update(FeatureDtos.MaintenanceUpdateRequest req, AdminPrincipal actor) {
        if (req == null) throw BusinessException.badRequest("请求不能为空");
        if (req.enabled() && (req.reason() == null || req.reason().trim().isEmpty())) {
            throw BusinessException.badRequest("开启站点维护必须填写原因（会展示给用户）");
        }
        String reason = req.reason() == null ? null : req.reason().trim();
        if (reason != null && reason.length() > 200) {
            throw BusinessException.badRequest("原因不能超过 200 字");
        }
        if (req.windowStart() != null && req.windowEnd() != null
                && !req.windowStart().isBefore(req.windowEnd())) {
            throw BusinessException.badRequest("维护时段的结束时间必须晚于开始时间");
        }
        String state = req.enabled() ? "ON" : "OFF";
        write(state, req.enabled() ? reason : null, req.enabled() ? req.eta() : null,
                req.windowStart(), req.windowEnd(), actor);
        log.info("站点维护人工设置: {} -> {}{}", CODE, state,
                req.enabled() ? "，原因：" + reason : "");
    }

    /**
     * 只设置维护时段（不立即改变当前开关状态），到点由 {@link #applyWindow()} 自动开关。
     * 传 null/null 清空时段。
     */
    @Transactional
    public void updateWindow(LocalDateTime start, LocalDateTime end, String reason, AdminPrincipal actor) {
        if (start != null && end != null && !start.isBefore(end)) {
            throw BusinessException.badRequest("维护时段的结束时间必须晚于开始时间");
        }
        FeatureSwitch row = mapper.selectById(CODE);
        boolean isNew = row == null;
        if (isNew) {
            row = new FeatureSwitch();
            row.setCode(CODE);
            row.setState("OFF");
            row.setReason(reason);
        } else if (reason != null) {
            // 已有行也要更新原因：设置时段时前端带 reason，到点自动开启后维护页要展示它。
            // 清空时段时前端不传 reason（null），保留现有原因不动。
            row.setReason(reason.trim());
        }
        row.setWindowStart(start);
        row.setWindowEnd(end);
        row.setUpdatedBy(actor == null ? "system" : actor.username());
        row.setUpdatedAt(LocalDateTime.now());
        if (isNew) mapper.insert(row);
        else mapper.updateById(row);
        cache.delete(CACHE_KEY);
        log.info("站点维护时段设置: {} ~ {}", start, end);
    }

    /**
     * 定时任务：到 window_start 自动开启维护，到 window_end 自动关闭。
     *
     * <p>只在配置了完整时段时动作；关闭后清空时段避免每天重复触发。
     * 返回本轮是否改变了状态（给定时任务统计用）。
     */
    @Transactional
    public boolean applyWindow() {
        FeatureSwitch row = mapper.selectById(CODE);
        if (row == null || row.getWindowStart() == null || row.getWindowEnd() == null) return false;
        LocalDateTime now = LocalDateTime.now();
        boolean on = "ON".equalsIgnoreCase(row.getState());

        // 到开始时间、尚未维护 → 开启
        if (!now.isBefore(row.getWindowStart()) && now.isBefore(row.getWindowEnd()) && !on) {
            mapper.update(null, Wrappers.<FeatureSwitch>lambdaUpdate()
                    .eq(FeatureSwitch::getCode, CODE)
                    .set(FeatureSwitch::getState, "ON")
                    .set(FeatureSwitch::getUpdatedBy, "系统任务")
                    .set(FeatureSwitch::getUpdatedAt, now));
            cache.delete(CACHE_KEY);
            log.info("站点维护时段到点：自动开启（{} ~ {}）", row.getWindowStart(), row.getWindowEnd());
            return true;
        }
        // 过了结束时间、仍在维护 → 关闭并清空时段
        if (!now.isBefore(row.getWindowEnd()) && on) {
            mapper.update(null, Wrappers.<FeatureSwitch>lambdaUpdate()
                    .eq(FeatureSwitch::getCode, CODE)
                    .set(FeatureSwitch::getState, "OFF")
                    .set(FeatureSwitch::getReason, null)
                    .set(FeatureSwitch::getEta, null)
                    .set(FeatureSwitch::getWindowStart, null)
                    .set(FeatureSwitch::getWindowEnd, null)
                    .set(FeatureSwitch::getUpdatedBy, "系统任务")
                    .set(FeatureSwitch::getUpdatedAt, now));
            cache.delete(CACHE_KEY);
            log.info("站点维护时段结束：自动关闭并清空时段（原 {} ~ {}）",
                    row.getWindowStart(), row.getWindowEnd());
            return true;
        }
        return false;
    }

    private void write(String state, String reason, LocalDate eta,
                       LocalDateTime windowStart, LocalDateTime windowEnd, AdminPrincipal actor) {
        FeatureSwitch row = mapper.selectById(CODE);
        if (row == null) {
            row = new FeatureSwitch();
            row.setCode(CODE);
            row.setState(state);
            row.setReason(reason);
            row.setEta(eta);
            row.setWindowStart(windowStart);
            row.setWindowEnd(windowEnd);
            row.setUpdatedBy(actor == null ? "system" : actor.username());
            row.setUpdatedAt(LocalDateTime.now());
            mapper.insert(row);
        } else {
            mapper.update(null, Wrappers.<FeatureSwitch>lambdaUpdate()
                    .eq(FeatureSwitch::getCode, CODE)
                    .set(FeatureSwitch::getState, state)
                    .set(FeatureSwitch::getReason, reason)
                    .set(FeatureSwitch::getEta, eta)
                    // 人工操作清空时段：人工接管优先
                    .set(FeatureSwitch::getWindowStart, windowStart)
                    .set(FeatureSwitch::getWindowEnd, windowEnd)
                    .set(FeatureSwitch::getUpdatedBy, actor == null ? "system" : actor.username())
                    .set(FeatureSwitch::getUpdatedAt, LocalDateTime.now()));
        }
        cache.delete(CACHE_KEY);
        cache.delete(FEATURE_CACHE_KEY);
    }

    private static FeatureDtos.MaintenanceVO toVO(FeatureSwitch row, boolean on) {
        if (row == null) return new FeatureDtos.MaintenanceVO(false, null, null, null, null);
        return new FeatureDtos.MaintenanceVO(on,
                on ? row.getReason() : null,
                on ? row.getEta() : null,
                row.getWindowStart(), row.getWindowEnd());
    }

    private FeatureSwitch row() {
        String cached = cache.get(CACHE_KEY).orElse(null);
        if (cached != null) {
            String[] parts = cached.split("\\|", -1);
            if (parts.length == 5) {
                FeatureSwitch r = new FeatureSwitch();
                r.setState(parts[0]);
                r.setReason(parts[1].isEmpty() ? null : parts[1]);
                r.setEta(parts[2].isEmpty() ? null : LocalDate.parse(parts[2]));
                r.setWindowStart(parts[3].isEmpty() ? null : LocalDateTime.parse(parts[3], DTF));
                r.setWindowEnd(parts[4].isEmpty() ? null : LocalDateTime.parse(parts[4], DTF));
                return r;
            }
        }
        FeatureSwitch row = mapper.selectById(CODE);
        cache.set(CACHE_KEY, serialize(row), TTL);
        return row;
    }

    private static String serialize(FeatureSwitch row) {
        if (row == null) return "OFF||||";
        return (row.getState() == null ? "OFF" : row.getState()) + "|"
                + (row.getReason() == null ? "" : row.getReason().replace("|", "／")) + "|"
                + (row.getEta() == null ? "" : row.getEta().toString()) + "|"
                + (row.getWindowStart() == null ? "" : row.getWindowStart().format(DTF)) + "|"
                + (row.getWindowEnd() == null ? "" : row.getWindowEnd().format(DTF));
    }
}
