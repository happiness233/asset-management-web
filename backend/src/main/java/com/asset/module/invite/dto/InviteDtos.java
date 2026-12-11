package com.asset.module.invite.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 邀请码管理接口的请求 / 响应体。
 *
 * <p>状态口径：库里只有 {@code UNUSED / USED / DISABLED} 三种，
 * 前端看到的 {@code EXPIRED}、{@code VOID} 都是**返回时推导**的展示值——
 * 过期不是一次写操作，作废走 {@code DISABLED}（与注册校验保持一致）。
 */
public final class InviteDtos {

    private InviteDtos() {
    }

    /** 邀请码视图（前端 {@code InviteCode}） */
    public record InviteCodeVO(
            Long id,
            String code,
            String status,
            /** yyyy-MM-dd；长期有效返回空串 */
            String expireAt,
            String boundCompany,
            Long boundAccountId,
            String remark,
            String createdAt,
            String usedAt,
            String voidReason,
            boolean deleted,
            String deletedAt
    ) {
    }

    /** 生成邀请码 */
    public record GenerateRequest(
            @Min(value = 1, message = "单次至少生成 1 个")
            Integer count,

            @Min(value = 1, message = "有效期需大于 0 天")
            Integer validDays,

            @Size(max = 255, message = "备注过长")
            String remark
    ) {
    }

    /** 作废邀请码 */
    public record VoidRequest(
            @NotBlank(message = "请填写作废原因")
            @Size(max = 200, message = "原因过长")
            String reason
    ) {
    }

    /** 生成结果：返回新码，前端可直接展示/复制 */
    public record GenerateResult(List<InviteCodeVO> created) {
    }
}
