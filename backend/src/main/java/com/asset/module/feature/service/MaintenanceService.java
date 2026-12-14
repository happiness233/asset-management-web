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

/**
 * 站点维护（独立于功能开关）。
 *
 * <p>为什么从 FeatureCatalog 拆出来：通用功能开关是"ON=功能可用、OFF=停用"，
 * 而站点维护是"开启=全站不可用"——语义正好相反。混在一起会让管理页措辞别扭
 * （"停用维护页"到底是关维护还是开维护？），代码里也得到处写例外判断。
 * 这里对外只暴露 {@code enabled / reason / eta}，不碰功能开关那套三态。
 *
 * <p>存储仍复用 sys_feature_switch 的 SITE_MAINTENANCE 行（state 列 ON=维护中、OFF=正常），
 * 只是不与通用开关共享状态语义与缓存。
 */
@Service
public class MaintenanceService {

    private static final Logger log = LoggerFactory.getLogger(MaintenanceService.class);
    static final String CODE = "SITE_MAINTENANCE";
    private static final String CACHE_KEY = "site:maintenance";
    /** 通用功能开关的缓存 key：站点准入关停也影响维护态，改维护配置时一并失效 */
    private static final String FEATURE_CACHE_KEY = "feature:states";
    private static final Duration TTL = Duration.ofSeconds(5);

    private final FeatureSwitchMapper mapper;
    private final CacheStore cache;

    public MaintenanceService(FeatureSwitchMapper mapper, CacheStore cache) {
        this.mapper = mapper;
        this.cache = cache;
    }

    /** 是否维护中：默认 false（没配过就是正常开放，绝不默认全站维护把自己锁门外） */
    public boolean enabled() {
        FeatureSwitch row = row();
        return row != null && "ON".equalsIgnoreCase(row.getState());
    }

    /** 对外状态：原因 / 预计恢复 */
    public FeatureDtos.MaintenanceVO state() {
        FeatureSwitch row = row();
        boolean on = row != null && "ON".equalsIgnoreCase(row.getState());
        return new FeatureDtos.MaintenanceVO(
                on,
                on && row != null ? row.getReason() : null,
                on && row != null ? row.getEta() : null);
    }

    /** 父级站点准入被关也会导致全站维护，这里给出原因（没写就空，前端有通用文案） */
    public FeatureDtos.MaintenanceVO stateWithAccess(FeatureSwitch accessRow) {
        FeatureDtos.MaintenanceVO own = state();
        if (own.enabled() || accessRow == null) return own;
        return new FeatureDtos.MaintenanceVO(true, accessRow.getReason(), accessRow.getEta());
    }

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
        String state = req.enabled() ? "ON" : "OFF";
        FeatureSwitch row = mapper.selectById(CODE);
        if (row == null) {
            row = new FeatureSwitch();
            row.setCode(CODE);
            row.setState(state);
            row.setReason(req.enabled() ? reason : null);
            row.setEta(req.enabled() ? req.eta() : null);
            row.setUpdatedBy(actor == null ? "system" : actor.username());
            row.setUpdatedAt(LocalDateTime.now());
            mapper.insert(row);
        } else {
            mapper.update(null, Wrappers.<FeatureSwitch>lambdaUpdate()
                    .eq(FeatureSwitch::getCode, CODE)
                    .set(FeatureSwitch::getState, state)
                    .set(FeatureSwitch::getReason, req.enabled() ? reason : null)
                    .set(FeatureSwitch::getEta, req.enabled() ? req.eta() : null)
                    .set(FeatureSwitch::getUpdatedBy, actor == null ? "system" : actor.username())
                    .set(FeatureSwitch::getUpdatedAt, LocalDateTime.now()));
        }
        cache.delete(CACHE_KEY);
        // 通用开关缓存也删：站点准入关停也影响维护态
        cache.delete(FEATURE_CACHE_KEY);
        log.info("站点维护: {} -> {}{}", CODE, state, req.enabled() ? "，原因：" + reason : "");
    }

    private FeatureSwitch row() {
        String cached = cache.get(CACHE_KEY).orElse(null);
        if (cached != null) {
            // 缓存里只存 state|reason|eta 的简化串
            String[] parts = cached.split("\\|", -1);
            if (parts.length == 3) {
                FeatureSwitch r = new FeatureSwitch();
                r.setState(parts[0]);
                r.setReason(parts[1].isEmpty() ? null : parts[1]);
                r.setEta(parts[2].isEmpty() ? null : LocalDate.parse(parts[2]));
                return r;
            }
        }
        FeatureSwitch row = mapper.selectById(CODE);
        cache.set(CACHE_KEY, serialize(row), TTL);
        return row;
    }

    private static String serialize(FeatureSwitch row) {
        if (row == null) return "OFF||";
        return (row.getState() == null ? "OFF" : row.getState()) + "|"
                + (row.getReason() == null ? "" : row.getReason().replace("|", "／")) + "|"
                + (row.getEta() == null ? "" : row.getEta().toString());
    }
}
