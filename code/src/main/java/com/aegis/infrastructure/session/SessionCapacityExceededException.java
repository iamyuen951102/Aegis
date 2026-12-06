package com.aegis.infrastructure.session;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 会话容量/配额不足（B-7）
 *
 * 统一为 **429 + Retry-After**：这是"暂时性、可重试"的语义，调用方应当退避后重试。
 * 之前全局容量返回 503、租户配额返回 429，同一个业务含义给了两种状态码，
 * 调用方不得不对两者分别处理（或干脆把 503 当成"服务挂了"而放弃重试）。
 *
 * 503 保留给"依赖不可用"（Redis 故障、外部服务不可达），与本类区分开：
 * 依赖故障重试可能立刻成功，容量不足则需要等已有会话释放。
 */
public class SessionCapacityExceededException extends ResponseStatusException {

    /** 建议的重试间隔（秒），写进 Retry-After 头 */
    private final long retryAfterSeconds;
    /** 便于调用方/监控区分的稳定错误码 */
    private final String code;

    private SessionCapacityExceededException(String code, String reason, long retryAfterSeconds) {
        super(HttpStatus.TOO_MANY_REQUESTS, reason);
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    /** 全局会话数达上限 */
    public static SessionCapacityExceededException globalCapacity(long retryAfterSeconds) {
        return new SessionCapacityExceededException("SESSION_CAPACITY",
                "session capacity reached, retry later", retryAfterSeconds);
    }

    /** 单租户配额达上限 */
    public static SessionCapacityExceededException tenantQuota(long retryAfterSeconds) {
        return new SessionCapacityExceededException("TENANT_QUOTA",
                "tenant session quota exceeded, retry later", retryAfterSeconds);
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }

    public String code() {
        return code;
    }
}
