package com.asset.common.exception;

import com.asset.common.api.R;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常处理：把异常收敛成统一响应体。
 *
 * <p>分两类：
 * <ul>
 *   <li>业务异常（{@link BusinessException}）：按自带状态码返回，message 直接给用户看；</li>
 *   <li>未预期异常：一律 500 + 通用文案，**堆栈只进日志**——
 *       把 SQL、类名、路径回传给前端等于免费给攻击者做信息收集。</li>
 * </ul>
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<R<Void>> handleBusiness(BusinessException e) {
        return ResponseEntity.status(e.getStatus()).body(R.fail(e.getStatus(), e.getMessage()));
    }

    /** @Valid 校验失败：取第一条错误提示，前端表单只需展示一句人话 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<R<Void>> handleInvalid(MethodArgumentNotValidException e) {
        FieldError first = e.getBindingResult().getFieldError();
        String message = first != null && first.getDefaultMessage() != null
                ? first.getDefaultMessage()
                : "请求参数不合法";
        return ResponseEntity.badRequest().body(R.fail(HttpStatus.BAD_REQUEST.value(), message));
    }

    @ExceptionHandler({MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<R<Void>> handleBadParam(Exception e) {
        return ResponseEntity.badRequest()
                .body(R.fail(HttpStatus.BAD_REQUEST.value(), "请求参数缺失或格式不正确"));
    }

    /**
     * 方法与路径不匹配（例如对只读的日志接口发 DELETE）。
     *
     * <p>必须单独处理：兜底的 {@code Exception} 会把它当 500 返回，
     * 那样「接口不存在/不支持」看起来像「服务挂了」，前端和监控都会误判。
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<R<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(R.fail(HttpStatus.METHOD_NOT_ALLOWED.value(), "该接口不支持此请求方法"));
    }

    /**
     * 路径没有对应的处理器（含"对只读接口发 DELETE"这种）。
     *
     * <p>Spring Boot 3.2 起，未匹配的请求会落到静态资源处理器并抛
     * {@code NoResourceFoundException}；不单独处理就会被兜底成 500，
     * 让人以为服务挂了。这里如实返回 404。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<R<Void>> handleNoResource(NoResourceFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(R.fail(HttpStatus.NOT_FOUND.value(), "接口不存在"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<R<Void>> handleUnexpected(Exception e) {
        log.error("未预期异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(R.fail(HttpStatus.INTERNAL_SERVER_ERROR.value(), "服务暂时不可用，请稍后重试"));
    }
}
