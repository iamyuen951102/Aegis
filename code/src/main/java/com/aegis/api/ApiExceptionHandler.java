package com.aegis.api;

import com.aegis.infrastructure.session.SessionCapacityExceededException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import jakarta.validation.ConstraintViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 统一异常响应
 *
 * 原则：
 * 1. 不把异常堆栈/内部类名返回给调用方（Leak 风险）
 * 2. 参数错误 -> 400，规则版本等状态冲突 -> 422，其余 -> 500
 * 3. 保留 traceId 字段位（后续接入链路追踪时填充）
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException e) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        e.getBindingResult().getFieldErrors()
                .forEach(error -> fieldErrors.putIfAbsent(error.getField(), error.getDefaultMessage()));
        return body(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "request validation failed", fieldErrors);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<Map<String, Object>> handleConstraintViolation(ConstraintViolationException e) {
        // 查询参数（@RequestParam + @Size/@Max）校验失败：400，而不是落到兜底 500
        return body(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "request validation failed", null);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException e) {
        return body(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", e.getMessage(), null);
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalState(IllegalStateException e) {
        return body(HttpStatus.UNPROCESSABLE_ENTITY, "RULE_STATE_INVALID", e.getMessage(), null);
    }

    /**
     * 容量/配额不足（B-7）：429 + Retry-After
     *
     * 单独处理而不走通用 ResponseStatusException：调用方需要 Retry-After 才知道该等多久，
     * 也需要稳定 code 区分"等一下再来"与"依赖挂了"。
     */
    @ExceptionHandler(SessionCapacityExceededException.class)
    public ResponseEntity<Map<String, Object>> handleCapacity(SessionCapacityExceededException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", String.valueOf(e.retryAfterSeconds()))
                .body(payload(HttpStatus.TOO_MANY_REQUESTS, e.code(), e.getReason(), null));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> handleResponseStatus(ResponseStatusException e) {
        // 保留框架层语义（404/405/415 等），不要把明确的 4xx 变成 500
        HttpStatus status = HttpStatus.resolve(e.getStatusCode().value());
        HttpStatus resolved = status == null ? HttpStatus.INTERNAL_SERVER_ERROR : status;
        return body(resolved, "HTTP_" + resolved.value(), e.getReason(), null);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Map<String, Object>> handleMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        return body(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", e.getMessage(), null);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<Map<String, Object>> handleMediaType(HttpMediaTypeNotSupportedException e) {
        return body(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE",
                "Content-Type must be application/json", null);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Map<String, Object>> handleMissingParam(MissingServletRequestParameterException e) {
        return body(HttpStatus.BAD_REQUEST, "MISSING_PARAMETER",
                "missing required parameter: " + e.getParameterName(), null);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Map<String, Object>> handleNoResource(NoResourceFoundException e) {
        // 路径不存在是 404 语义，不能被 Exception 兜底吞成 500
        return body(HttpStatus.NOT_FOUND, "NOT_FOUND", "resource not found", null);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleUnreadableBody(HttpMessageNotReadableException e) {
        // 不回显原始 body（可能含敏感数据）
        return body(HttpStatus.BAD_REQUEST, "MALFORMED_JSON", "request body is not readable", null);
    }

    /**
     * 兜底：框架内建异常已在上面显式处理，这里只接未预期的运行时异常
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleUnexpected(Exception e) {
        // 不返回 e.getMessage()：可能含内部路径/SQL 片段
        return body(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "unexpected server error", null);
    }

    private static ResponseEntity<Map<String, Object>> body(
            HttpStatus status, String code, String message, Map<String, String> details) {
        return ResponseEntity.status(status).body(payload(status, code, message, details));
    }

    private static Map<String, Object> payload(
            HttpStatus status, String code, String message, Map<String, String> details) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("timestamp", Instant.now());
        payload.put("status", status.value());
        payload.put("code", code);
        payload.put("message", message);
        payload.put("traceId", null);
        if (details != null && !details.isEmpty()) {
            payload.put("details", details);
        }
        return payload;
    }
}
