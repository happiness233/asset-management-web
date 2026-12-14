package com.asset.module.feature.service;

import com.asset.common.cache.CacheStore;
import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.admin.service.AuditActions;
import com.asset.module.admin.service.AuditTarget;
import com.asset.module.feature.dto.FeatureDtos;
import com.asset.module.feature.entity.FeatureSwitch;
import com.asset.module.feature.mapper.FeatureSwitchMapper;
import com.asset.security.AdminPrincipal;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 功能开关的读写与判定（v5.87）。
 *
 * <p>三个要点：
 * <ol>
 *   <li><b>缓存 5 秒</b>：每个请求都要判一次，直接查库等于把开关变成压测工具。
 *       写操作立刻删 key，同实例马上生效；多实例最多 5 秒收敛（dev 用真 Redis 时是共享的）；</li>
 *   <li><b>父级短路</b>：判定走 {@link FeatureCatalog#chain(String)}，取整条链上最严重的一档；</li>
 *   <li><b>读不到按启用</b>：缓存和库都挂了不该让整站变维护页。安全相关的拦截另有失败闭合策略，
 *       不靠这一层兜。</li>
 * </ol>
 */
@Service
public class FeatureSwitchService {

    private static final Logger log = LoggerFactory.getLogger(FeatureSwitchService.class);
    private static final String CACHE_KEY = "feature:states";
    private static final Duration TTL = Duration.ofSeconds(5);
    /** 到期自动恢复的审计主体：不是人点的，要能在日志里一眼看出来 */
    private static final com.asset.security.AdminPrincipal SYSTEM_ACTOR = new com.asset.security.AdminPrincipal(
            null, "系统任务", "SYSTEM", java.util.Set.of(), null, false, null, null, null);

    private final FeatureSwitchMapper mapper;
    private final CacheStore cache;
    private final AdminOperationLogger operationLogger;

    public FeatureSwitchService(FeatureSwitchMapper mapper, CacheStore cache,
                                AdminOperationLogger operationLogger) {
        this.mapper = mapper;
        this.cache = cache;
        this.operationLogger = operationLogger;
    }

    // ------------------------------------------------------------------
    //  读取
    // ------------------------------------------------------------------

    /** 原始状态表（不含父级推导），带 5 秒缓存 */
    private Map<String, String> rawStates() {
        String cached = cache.get(CACHE_KEY).orElse(null);
        if (cached != null) return parse(cached);
        Map<String, String> map = new HashMap<>();
        try {
            for (FeatureSwitch row : mapper.selectList(null)) {
                map.put(row.getCode(), normalize(row.getState()));
            }
        } catch (Exception e) {
            // 库异常时按"全部启用"处理：维护页不该因为查不到开关而挂掉
            log.warn("读取功能开关失败，按全部启用处理：{}", e.getMessage());
            return Map.of();
        }
        cache.set(CACHE_KEY, serialize(map), TTL);
        return map;
    }

    /** 生效状态：自身与所有祖先取最严重的一档 */
    public String effectiveState(String code) {
        return effectiveFrom(rawStates(), code);
    }

    /**
     * 同一份快照内推导生效状态。
     *
     * <p>管理页要同时给出「自身状态」和「生效状态」：如果前者直查库、后者走缓存，
     * 刚改完开关的那几秒会出现"自身启用、生效停用"的自相矛盾——运营会以为开关坏了。
     * 统一用一次 `rawStates()` 的快照，两边必然一致。
     */
    private String effectiveFrom(Map<String, String> raw, String code) {
        int worst = 0;
        for (String item : FeatureCatalog.chain(code)) {
            worst = Math.max(worst, FeatureCatalog.severity(normalize(raw.get(item))));
        }
        // 关联约束：例如资产专区只读时，「提交意向 / 抢先锁定」也跟着只读。
        // 只下探一层，不再递归，避免配置成环后死循环。
        for (String related : FeatureCatalog.relatedOf(code)) {
            for (String item : FeatureCatalog.chain(related)) {
                worst = Math.max(worst, FeatureCatalog.severity(normalize(raw.get(item))));
            }
        }
        return worst >= 2 ? FeatureCatalog.OFF
                : worst == 1 ? FeatureCatalog.READONLY : FeatureCatalog.ON;
    }

    /** 这次请求是否要拦：OFF 全拦，READONLY 只放读（敏感读功能例外） */
    public boolean blocks(String code, String method) {
        String state = effectiveState(code);
        if (FeatureCatalog.OFF.equals(state)) return true;
        if (FeatureCatalog.READONLY.equals(state)) {
            // 「查看证件明文」这类接口本身就是 GET，只读对它等于没停，
            // 所以按 OFF 处理；否则后台设成"只读"后敏感数据照样能看
            if (FeatureCatalog.SENSITIVE_READ.contains(code)) return true;
            return !isReadMethod(method);
        }
        return false;
    }

    public static boolean isReadMethod(String method) {
        return "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)
                || "OPTIONS".equalsIgnoreCase(method);
    }

    /** 停用原因与预计恢复时间（维护页展示） */
    public FeatureSwitch rowOf(String code) {
        return mapper.selectById(code);
    }

    /**
     * 站点是否处于维护态。
     *
     * <p>维护页开关 {@code SITE_MAINTENANCE} 用 **ON = 维护中**（与常规"OFF=停用"相反，
     * 因为它本身就是"开启维护"这个动作）；父级「站点准入」被停用也等价于全站维护。
     * 原因取维护开关自身填写的说明，没填则退回父级的。
     */
    public boolean inMaintenance() {
        // 维护开关本身：ON = 维护中。注意该开关与常规"无记录=ON=启用"语义相反，
        // 所以必须要求库里**显式有记录且为 ON**才算维护——没配过就是正常开放，
        // 否则新装环境默认会全站维护，把自己锁在门外。
        FeatureSwitch row = mapper.selectById("SITE_MAINTENANCE");
        boolean maintenanceOn = row != null && FeatureCatalog.ON.equals(normalize(row.getState()));
        // 父级站点准入停用 = 整个站点关闭，同样进入维护态
        boolean accessClosed = !FeatureCatalog.ON.equals(effectiveState("SITE_ACCESS"));
        return maintenanceOn || accessClosed;
    }

    /** 维护提示：原因 / 预计恢复。取维护开关这一行，没写就空，前端有通用文案兜底。 */
    public FeatureSwitch maintenanceRow() {
        return noticeOf("SITE_MAINTENANCE");
    }

    /**
     * 找到"真正导致不可用"的那一行。
     *
     * <p>子功能自身是 ON、但父功能被停用时，原因写在父功能上——
     * 直接取子功能的行会拿到 null，维护页就只剩一句干巴巴的通用文案。
     */
    public FeatureSwitch noticeOf(String code) {
        FeatureSwitch best = null;
        for (String item : FeatureCatalog.chain(code)) {
            best = worse(best, mapper.selectById(item));
        }
        // 关联码也要带出原因：资产专区只读时，意向按钮锁住的原因写在 ASSET_ZONE 上，
        // 只看 INTENT_SUBMIT 这一行会拿到 null，提示就只剩一句干巴巴的"维护中"
        for (String related : FeatureCatalog.relatedOf(code)) {
            for (String item : FeatureCatalog.chain(related)) {
                best = worse(best, mapper.selectById(item));
            }
        }
        return best;
    }

    /** 两行里取更严重的那条（都启用或都为空返回原值） */
    private FeatureSwitch worse(FeatureSwitch current, FeatureSwitch candidate) {
        if (candidate == null || FeatureCatalog.ON.equals(normalize(candidate.getState()))) {
            return current;
        }
        if (current == null
                || FeatureCatalog.severity(candidate.getState()) > FeatureCatalog.severity(current.getState())) {
            return candidate;
        }
        return current;
    }

    public List<FeatureDtos.FeatureVO> adminList() {
        Map<String, FeatureSwitch> rows = new HashMap<>();
        for (FeatureSwitch row : mapper.selectList(null)) {
            rows.put(row.getCode(), row);
        }
        // 自身状态与生效状态取自同一快照，避免刚改完时两者短暂打架
        Map<String, String> snapshot = new HashMap<>();
        rows.forEach((code, row) -> snapshot.put(code, normalize(row.getState())));
        List<FeatureDtos.FeatureVO> list = new ArrayList<>();
        for (FeatureCatalog.Def def : FeatureCatalog.ALL) {
            FeatureSwitch row = rows.get(def.code());
            String state = normalize(row == null ? null : row.getState());
            list.add(new FeatureDtos.FeatureVO(
                    def.code(), def.name(), def.parent(), def.scope(), def.desc(),
                    List.copyOf(def.tabs()),
                    state, effectiveFrom(snapshot, def.code()),
                    row == null ? null : row.getReason(),
                    row == null ? null : row.getEta(),
                    row == null ? null : row.getUpdatedBy(),
                    row == null ? null : row.getUpdatedAt()));
        }
        return list;
    }

    /** 前台只关心前台功能，且只下发状态/原因/恢复时间 */
    public List<FeatureDtos.PortalFeatureVO> portalList() {
        List<FeatureDtos.PortalFeatureVO> list = new ArrayList<>();
        for (FeatureCatalog.Def def : FeatureCatalog.ALL) {
            if (FeatureCatalog.SCOPE_ADMIN.equals(def.scope())) continue;
            String effective = effectiveState(def.code());
            if (FeatureCatalog.ON.equals(effective)) continue;
            FeatureSwitch row = noticeOf(def.code());
            list.add(new FeatureDtos.PortalFeatureVO(def.code(), effective,
                    row == null ? null : row.getReason(),
                    row == null ? null : row.getEta()));
        }
        return list;
    }

    /**
     * 后台生效状态（给按钮锁定用）：只返回后台/共用范围内**非启用**的功能。
     *
     * <p>和 {@link #portalList()} 的区别：那个只给前台功能。
     * 后台页面要锁「标记成交」「批量操作」这些按钮，就必须能读到 ADMIN 范围的状态；
     * 而完整清单（{@link #adminList()}）要 `FEATURE` 权限，运营管理员没有。
     * 所以单独开一条"已登录即可读、只给不可用项"的窄接口。
     */
    public List<FeatureDtos.PortalFeatureVO> adminEffectiveList() {
        List<FeatureDtos.PortalFeatureVO> list = new ArrayList<>();
        for (FeatureCatalog.Def def : FeatureCatalog.ALL) {
            if (FeatureCatalog.SCOPE_PORTAL.equals(def.scope())) continue;
            String effective = effectiveState(def.code());
            if (FeatureCatalog.ON.equals(effective)) continue;
            FeatureSwitch row = noticeOf(def.code());
            list.add(new FeatureDtos.PortalFeatureVO(def.code(), effective,
                    row == null ? null : row.getReason(),
                    row == null ? null : row.getEta()));
        }
        return list;
    }

    /**
     * 到点自动恢复：预计恢复日 <= 今天、仍处于只读/停用的功能，改回启用。
     *
     * <p>语义刻意做成"到期即恢复"而不是"到期提醒人来看看"：`eta` 是运营对外的承诺，
     * 到期还挂着维护页，比没定日期更糟。要延长就改 `eta`，不要把逻辑做成"到期只提醒"。
     *
     * <p>按代码条件更新（`state <> 'ON'`）再改，避免人工刚好在跑批的瞬间恢复后又被覆盖；
     * 单条功能各写一条审计，便于回答"这个功能是谁、什么时候恢复的"。
     *
     * @return 本轮恢复的功能数
     */
    @Transactional
    public int restoreExpired() {
        LocalDate today = LocalDate.now();
        List<FeatureSwitch> due = mapper.selectList(Wrappers.<FeatureSwitch>lambdaQuery()
                .ne(FeatureSwitch::getState, FeatureCatalog.ON)
                .isNotNull(FeatureSwitch::getEta)
                .le(FeatureSwitch::getEta, today));
        if (due.isEmpty()) return 0;
        int restored = 0;
        for (FeatureSwitch row : due) {
            int changed = mapper.update(null, Wrappers.<FeatureSwitch>lambdaUpdate()
                    .eq(FeatureSwitch::getCode, row.getCode())
                    .ne(FeatureSwitch::getState, FeatureCatalog.ON)
                    .set(FeatureSwitch::getState, FeatureCatalog.ON)
                    .set(FeatureSwitch::getReason, null)
                    .set(FeatureSwitch::getEta, null)
                    .set(FeatureSwitch::getUpdatedBy, "系统任务")
                    .set(FeatureSwitch::getUpdatedAt, LocalDateTime.now()));
            if (changed == 0) continue;
            restored++;
            String name = FeatureCatalog.find(row.getCode())
                    .map(FeatureCatalog.Def::name).orElse(row.getCode());
            operationLogger.entry(SYSTEM_ACTOR, "功能开关", AuditActions.FEATURE_TOGGLE)
                    .target(AuditTarget.FEATURE, "功能 " + name)
                    .detail("预计恢复日（" + row.getEta() + "）已到，自动恢复启用")
                    .diff(stateLabel(row.getState()), "启用")
                    .write();
            log.info("功能开关 {} 预计恢复日 {} 已到，自动恢复启用", row.getCode(), row.getEta());
        }
        if (restored > 0) cache.delete(CACHE_KEY);
        return restored;
    }

    // ------------------------------------------------------------------
    //  写入
    // ------------------------------------------------------------------

    @Transactional
    public void update(String code, FeatureDtos.UpdateRequest req, AdminPrincipal actor) {
        FeatureCatalog.Def def = FeatureCatalog.find(code)
                .orElseThrow(() -> BusinessException.badRequest("功能码不存在：" + code));
        if (req == null || req.state() == null || req.state().isBlank()) {
            throw BusinessException.badRequest("请选择目标状态");
        }
        String next = req.state().trim().toUpperCase();
        if (!FeatureCatalog.validState(next)) {
            throw BusinessException.badRequest("状态只能是 ON / READONLY / OFF");
        }
        // 停用/只读必须写原因：这句话会原样出现在用户看到的维护页上
        String reason = req.reason() == null ? null : req.reason().trim();
        if (!FeatureCatalog.ON.equals(next) && (reason == null || reason.isEmpty())) {
            throw BusinessException.badRequest("停用或只读时必须填写原因（会展示给用户）");
        }
        if (reason != null && reason.length() > 200) {
            throw BusinessException.badRequest("原因不能超过 200 字");
        }
        LocalDate eta = req.eta();

        FeatureSwitch row = mapper.selectById(code);
        String before = normalize(row == null ? null : row.getState());
        if (row == null) {
            row = new FeatureSwitch();
            row.setCode(code);
            row.setState(next);
            row.setReason(FeatureCatalog.ON.equals(next) ? null : reason);
            row.setEta(FeatureCatalog.ON.equals(next) ? null : eta);
            row.setUpdatedBy(actor == null ? "system" : actor.username());
            row.setUpdatedAt(LocalDateTime.now());
            mapper.insert(row);
        } else {
            mapper.update(null, Wrappers.<FeatureSwitch>lambdaUpdate()
                    .eq(FeatureSwitch::getCode, code)
                    .set(FeatureSwitch::getState, next)
                    // 恢复启用时把原因与预计恢复一起清掉，避免下次再停用时显示旧原因
                    .set(FeatureSwitch::getReason, FeatureCatalog.ON.equals(next) ? null : reason)
                    .set(FeatureSwitch::getEta, FeatureCatalog.ON.equals(next) ? null : eta)
                    .set(FeatureSwitch::getUpdatedBy, actor == null ? "system" : actor.username())
                    .set(FeatureSwitch::getUpdatedAt, LocalDateTime.now()));
        }
        cache.delete(CACHE_KEY);

        operationLogger.entry(actor, "功能开关", AuditActions.FEATURE_TOGGLE)
                .target(AuditTarget.FEATURE, "功能 " + def.name())
                .detail("调整功能状态" + (reason == null || reason.isEmpty() ? "" : "，原因：" + reason))
                .diff(stateLabel(before), stateLabel(next))
                .write();
        log.info("功能开关 {}: {} -> {}{}", code, before, next,
                reason == null || reason.isEmpty() ? "" : "（" + reason + "）");
    }

    private static String stateLabel(String state) {
        return switch (normalize(state)) {
            case FeatureCatalog.OFF -> "停用";
            case FeatureCatalog.READONLY -> "只读";
            default -> "启用";
        };
    }

    private static String normalize(String state) {
        return FeatureCatalog.validState(state) ? state : FeatureCatalog.ON;
    }

    private static String serialize(Map<String, String> map) {
        StringBuilder sb = new StringBuilder();
        map.forEach((k, v) -> sb.append(k).append('=').append(v).append('\n'));
        return sb.toString();
    }

    private static Map<String, String> parse(String text) {
        Map<String, String> map = new HashMap<>();
        for (String line : text.split("\n")) {
            int idx = line.indexOf('=');
            if (idx > 0) map.put(line.substring(0, idx), line.substring(idx + 1));
        }
        return map;
    }
}
