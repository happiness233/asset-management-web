package com.asset.module.lead.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 追加跟进记录 / 变更线索状态 / 标记成交的请求体。
 *
 * <p>放在一个文件里是因为它们都很小，且都属于"对某条线索做动作"。
 */
public final class LeadActions {

    private LeadActions() {
    }

    /** 追加跟进记录 */
    public record FollowRequest(
            @NotBlank(message = "请填写跟进内容")
            @Size(max = 1000, message = "跟进内容过长")
            String content,

            /** PHONE / WECHAT / VISIT / OTHER */
            String followType,

            /** 下次跟进时间，格式 yyyy-MM-dd HH:mm:ss，可空 */
            String nextTime,

            /** 本次跟进后要把线索改成什么状态，可空 */
            String statusAfter
    ) {
    }

    /** 手工变更线索状态（只允许 FOLLOWING / VALID / INVALID） */
    public record StatusRequest(
            @NotBlank(message = "请选择目标状态") String status,
            String remark
    ) {
    }

    /** 标记成交 */
    public record DealRequest(String remark) {
    }

    /** 批量删除 */
    public record IdsRequest(java.util.List<Long> ids) {
    }

    /** 批量分配跟进人 */
    public record AssignRequest(java.util.List<Long> ids, Long handlerId) {
    }
}
