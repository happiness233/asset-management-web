package com.asset.module.log.dto;

/**
 * 操作日志视图（前端 {@code OperationLog}）。
 *
 * <p>{@code type} 取 {@code operation_type}（前端 OperationType 枚举），
 * 为空时退回 {@code operation} 自由文本——历史日志没有类型列，不能因此查不出来。
 *
 * <p>{@code immutable} 恒为 true：日志只读、不提供删除接口，
 * 审计表一旦能被应用层删改就不叫审计了。
 */
public record OperationLogVO(
        Long id,
        String type,
        String domain,
        String targetType,
        String targetName,
        String detail,
        String operator,
        String operatorRole,
        String ip,
        String ua,
        String before,
        String after,
        /** 是否成功；只读账号被拒的尝试为 false（success=0） */
        boolean success,
        /** 失败原因（越权尝试时写拒绝文案） */
        String errorMsg,
        boolean immutable,
        String createdAt
) {
}
