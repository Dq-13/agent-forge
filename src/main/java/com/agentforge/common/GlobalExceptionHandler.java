package com.agentforge.common;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常处理器。
 * <p>
 * 作用：把散落在各处的异常统一转成 Result 格式，避免每个 Controller 都写 try-catch。
 * <p>
 * 处理策略：把可预期的【客户端错误】都显式映射成 4xx，
 * 只有真正未预期的异常才落到兜底返回 500。
 * <p>
 * 这样做的意义：监控里的 5xx 数量就等于真实的服务端故障数，
 * 不会被客户端错误（参数写错、JSON 格式错）污染。
 * <p>
 * 1. 业务异常         → 具体提示（"用户名已存在"），HTTP 400/409
 * 2. 请求体校验失败   → 校验失败原因，HTTP 400
 * 3. 方法参数校验失败 → 校验失败原因，HTTP 400
 * 4. 请求体解析失败   → "请求体格式错误"，HTTP 400
 * 5. 兜底            → "系统繁忙"，完整堆栈只打日志，HTTP 500
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 业务异常（可预期）。
     * <p>
     * 用 ResponseEntity 是为了让 HTTP 状态码和业务码一致：
     * 业务码 409 → HTTP 409 Conflict
     * 这样前端拦截器和运维监控都能正确识别。
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<Void>> handleBusinessException(BusinessException e) {
        log.warn("业务异常：code={}, message={}", e.getCode(), e.getMessage());
        HttpStatus status = HttpStatus.resolve(e.getCode()) != null
                ? HttpStatus.valueOf(e.getCode())
                : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status)
                .body(Result.error(e.getCode(), e.getMessage()));
    }

    /**
     * 参数校验失败。
     * <p>
     * ⚠️ 这里捕获的是「@Valid @RequestBody」校验失败 —— 抛 MethodArgumentNotValidException。
     * 下面那个是「方法参数上的 @Min/@Max/@Size」失败 —— 抛 ConstraintViolationException。
     * 两者是完全不同的异常，必须分别处理，否则会掉进兜底分支返回 500，
     * 让你误以为是服务器错误，其实是参数没通过校验。
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Void>> handleValidationException(MethodArgumentNotValidException e) {
        FieldError fieldError = e.getBindingResult().getFieldError();
        String message = fieldError != null ? fieldError.getDefaultMessage() : "参数校验失败";
        log.warn("请求体校验失败：{}", message);
        return ResponseEntity.badRequest()
                .body(Result.error(400, message));
    }

    /**
     * 方法参数校验失败（@Validated 加在 Controller 类上时，@Min/@Max 等注解作用在方法参数上）。
     * 典型场景：分页参数 pageSize 超过 @Max(100)。
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<Result<Void>> handleConstraintViolationException(ConstraintViolationException e) {
        String message = e.getConstraintViolations().stream()
                .findFirst()
                .map(ConstraintViolation::getMessage)
                .orElse("参数校验失败");
        log.warn("参数校验失败：{}", message);
        return ResponseEntity.badRequest()
                .body(Result.error(400, message));
    }

    /**
     * 请求体无法解析 —— 客户端发来的 JSON 格式非法。
     * <p>
     * ⚠️ 这类情况必须返回 400，绝不能掉进兜底的 500。
     * <p>
     * 原因：这是【客户端】的问题，不是服务器故障。
     * 如果返回 500，会带来三个后果：
     * 1. 前端以为服务挂了，可能触发无意义的重试
     * 2. 运维监控里的 5xx 告警会被这类请求刷满
     * 3. 排查时你会去翻服务器日志，而真正的问题在客户端
     * <p>
     * 常见触发场景（都是客户端问题）：
     * - JSON 语法错误（缺引号、多逗号、用了单引号）
     * - Content-Type 不是 application/json 却发了 JSON 体
     * - 请求体为空，但接口要求 @RequestBody
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> handleNotReadableException(HttpMessageNotReadableException e) {
        log.warn("请求体解析失败：{}", e.getMessage());
        return ResponseEntity.badRequest()
                .body(Result.error(400, "请求体格式错误，请检查 JSON 语法"));
    }

    /**
     * 兜底：未预期的异常。
     * <p>
     * ⚠️ 两条纪律：
     * 1. 完整堆栈打到日志（否则线上出问题无从下手）
     * 2. 返回给前端的只有模糊提示（不要把 SQL、堆栈、内部路径泄露出去）
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleException(Exception e) {
        log.error("系统异常：", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Result.error(500, "系统繁忙，请稍后再试"));
    }
}