package com.asset.module.feature.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public final class FeatureDtos {

    /**
     * 后台列表项。
     *
     * @param tabs           管理页分组（前台 / 后台 / 客服）；一个功能可以同时出现在多个分组
     * @param state          该功能自身的状态
     * @param effectiveState 叠加父级之后的实际状态（父级停用时子功能也是 OFF，但库里没改，
     *                       所以要分开返回，否则运营会以为开关失灵）
     */
    public record FeatureVO(String code, String name, String parent, String scope, String desc,
                            List<String> tabs,
                            String state, String effectiveState, String reason, LocalDate eta,
                            String updatedBy, LocalDateTime updatedAt) {}

    public record UpdateRequest(String state, String reason, LocalDate eta) {}

    /** 前台只拿得到"能不能用 + 为什么不能用" */
    public record PortalFeatureVO(String code, String state, String reason, LocalDate eta) {}

    // ---- 站点维护：独立于功能开关，避免"ON=维护中"与通用"ON=启用"语义混淆 ----
    /** 维护状态：enabled=true 表示全站维护中；windowStart/End 为计划维护时段 */
    public record MaintenanceVO(boolean enabled, String reason, LocalDate eta,
                                LocalDateTime windowStart, LocalDateTime windowEnd) {}
    /** 后台设置维护：开启必须填原因；eta 与时段可空 */
    public record MaintenanceUpdateRequest(boolean enabled, String reason, LocalDate eta,
                                           LocalDateTime windowStart, LocalDateTime windowEnd) {}

    private FeatureDtos() {
    }
}
