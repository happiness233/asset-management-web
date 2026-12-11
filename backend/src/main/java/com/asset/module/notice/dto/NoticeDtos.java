package com.asset.module.notice.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 协同消息的请求 / 响应体。
 *
 * <p>{@code target} 与 {@code toAccountIds} 同时给出时**以指定人为准**：
 * 否则会出现「以为只发给了张三、其实全员都收到」。
 */
public final class NoticeDtos {

    private NoticeDtos() {
    }

    /**
     * 消息视图：{@code read} 是按当前登录管理员算的，不是全局状态。
     *
     * <p>{@code fromAccountId} 来自 {@code created_by}，供前端判断「这条能不能回复」
     * （系统通知为 null、自己发的自己不回）。只下发账号 ID，不下发手机号等敏感信息。
     */
    public record NoticeVO(
            Long id,
            String kind,
            String title,
            String content,
            String link,
            String from,
            String fromRole,
            Long fromAccountId,
            String target,
            List<Long> toAccountIds,
            boolean read,
            String createdAt
    ) {
    }

    /** 发送协同消息 */
    public record SendRequest(
            @NotBlank(message = "请填写标题")
            @Size(max = 200, message = "标题过长")
            String title,

            @NotBlank(message = "请填写内容")
            @Size(max = 1000, message = "内容过长")
            String content,

            /** ALL / SYSTEM / SUPER / ADMIN */
            String target,

            /** 指定接收人账号 ID；非空时忽略 target */
            List<Long> toAccountIds,

            /**
             * 回复的原消息 ID；非空时为「回复」模式：
             * 接收人由服务端从原消息的 created_by 推定，忽略前端传的 target/toAccountIds，
             * 并校验当前管理员确实看得到原消息（防越权回复）。
             */
            Long replyTo
    ) {
    }

    /** 可选接收人（不含手机号等敏感信息） */
    public record ContactVO(Long id, String username, String displayName, String adminRole) {
    }
}
