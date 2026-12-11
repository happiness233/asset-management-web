package com.asset.common.api;

/**
 * 统一响应体。
 *
 * <p>{@code code = 0} 表示成功，其余为业务/鉴权错误码（与 HTTP 状态码保持一致，
 * 便于前端拦截器只判断一处）。前端 {@code utils/request.ts} 按此契约解包：
 * 成功时取出 {@code data}，非 0 一律 reject 并提示 {@code message}。
 *
 * <p>为什么不用 HTTP 200 包一切错误：网关、监控、浏览器缓存都依赖状态码，
 * 全 200 会让「401 未登录」在链路层面消失，排查时只能翻响应体。
 */
public record R<T>(int code, String message, T data) {

    public static final int OK = 0;

    public static <T> R<T> ok(T data) {
        return new R<>(OK, "ok", data);
    }

    public static R<Void> ok() {
        return new R<>(OK, "ok", null);
    }

    public static <T> R<T> fail(int code, String message) {
        return new R<>(code, message, null);
    }
}
