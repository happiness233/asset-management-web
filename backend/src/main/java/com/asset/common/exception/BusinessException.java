package com.asset.common.exception;

import org.springframework.http.HttpStatus;

/**
 * 可预期的业务异常：由 {@link GlobalExceptionHandler} 转成 {@code R} 返回。
 *
 * <p>约定：{@code status} 只用于表达「前端该做什么」——
 * 401 清登录态跳登录页、403 提示无权限、400/409 提示原因、500 才算是 Bug。
 * 不要把所有失败都塞成 500，否则前端无法区分「密码错了」和「服务挂了」。
 */
public class BusinessException extends RuntimeException {

    private final int status;

    public BusinessException(String message) {
        this(HttpStatus.BAD_REQUEST.value(), message);
    }

    public BusinessException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int getStatus() {
        return status;
    }

    /** 400：参数/状态不满足业务规则 */
    public static BusinessException badRequest(String message) {
        return new BusinessException(HttpStatus.BAD_REQUEST.value(), message);
    }

    /** 401：未登录 / 凭据错误 / 会话失效 */
    public static BusinessException unauthorized(String message) {
        return new BusinessException(HttpStatus.UNAUTHORIZED.value(), message);
    }

    /** 403：已登录但无权限（封禁、职责分离、只读账号写操作） */
    public static BusinessException forbidden(String message) {
        return new BusinessException(HttpStatus.FORBIDDEN.value(), message);
    }

    /** 404：资源不存在 */
    public static BusinessException notFound(String message) {
        return new BusinessException(HttpStatus.NOT_FOUND.value(), message);
    }

    /** 429：请求过于频繁（登录限流、短信频控），前端应提示"稍后再试"而不是清登录态 */
    public static BusinessException tooManyRequests(String message) {
        return new BusinessException(HttpStatus.TOO_MANY_REQUESTS.value(), message);
    }
}
