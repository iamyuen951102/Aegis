package com.aegis.infrastructure.limiter;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 呼叫冷却：同一主体在 {@code minInterval} 内只允许一次外呼
 *
 * 语义："相同号码不能连续呼叫"。与频次限流分属两件事：
 * - 频次限流回答"窗口内打了几次"（计数器，可跨越多次外呼累积）；
 * - 冷却回答"距上一次多久"（占位键，TTL 到期即放行）。
 *
 * 故障处置：**fail-closed**（返回 false = 不放行）。冷却失守的结果是客户被连续骚扰，
 * 属红线；宁可少打一通，也不要在存储不可用时放行。
 *
 * 所有权（F-3）：预约成功返回 token，释放必须提供同一 token。
 * 之前只凭 tenant+phone 就能释放，等于冷却被无关调用方解除；现在不匹配即拒绝。
 */
public class CallCooldown {

    private static final Logger log = LoggerFactory.getLogger(CallCooldown.class);
    private static final long ERROR_LOG_INTERVAL_MILLIS = 60_000L;

    private final CooldownStore store;
    private final AtomicLong lastErrorLogAt = new AtomicLong();

    CallCooldown(CooldownStore store) {
        this.store = Objects.requireNonNull(store, "store cannot be null");
    }

    /**
     * 预约占位（reservation）：检查并占位同一步完成，原子拒绝并发重复呼叫。
     *
     * 语义说明（M-05 返工）：precheck 阶段占位是**预约**，不代表呼叫已经成功发起。
     * 若后续呼叫未发起/被下游拒绝，调用方应携带返回的 token 调用 {@link #release}；
     * 否则键会在 {@code minInterval} 到期后自然释放。宁可保守占位，也不放行高频重拨。
     *
     * @return granted = 允许本次外呼（携带释放令牌）；denied = 仍在冷却中或存储不可用
     */
    public CooldownReservation reserveWithToken(String tenantId, String subject, Duration minInterval) {
        Objects.requireNonNull(tenantId, "tenantId cannot be null");
        Objects.requireNonNull(subject, "subject cannot be null");
        if (tenantId.isBlank() || subject.isBlank()) {
            throw new IllegalArgumentException("tenantId/subject cannot be blank");
        }
        if (minInterval == null || minInterval.isZero() || minInterval.isNegative()) {
            throw new IllegalArgumentException("minInterval must be positive");
        }
        String key = key(tenantId, subject);
        String token = UUID.randomUUID().toString();
        try {
            boolean reserved = store.reserveIfAbsent(key, token, minInterval);
            return reserved ? CooldownReservation.granted(token) : CooldownReservation.denied();
        } catch (RuntimeException e) {
            logErrorThrottled(key, e);
            return CooldownReservation.denied();
        }
    }

    /**
     * 预约占位（不关心 token 的调用方）
     *
     * @return true = 允许本次外呼（并占位）；false = 仍在冷却中或存储不可用
     */
    public boolean reserve(String tenantId, String subject, Duration minInterval) {
        return reserveWithToken(tenantId, subject, minInterval).allowed();
    }

    /**
     * 兼容旧调用（等价于 {@link #reserve}）。
     *
     * @deprecated 语义上这是"预约"而非"已经允许呼叫"，新代码请用 {@link #reserve}
     */
    @Deprecated
    public boolean allow(String tenantId, String subject, Duration minInterval) {
        return reserve(tenantId, subject, minInterval);
    }

    /**
     * 释放结果
     *
     * <ul>
     *   <li>{@link #RELEASED} 已释放</li>
     *   <li>{@link #TOKEN_MISMATCH} 占位存在但 token 不是你的（403 语义）</li>
     *   <li>{@link #NOT_FOUND} 已过期或已被释放（幂等，可视为成功）</li>
     *   <li>{@link #UNAVAILABLE} 存储不可用（保守保留占位，503 语义）</li>
     * </ul>
     */
    public enum ReleaseResult {
        RELEASED,
        TOKEN_MISMATCH,
        NOT_FOUND,
        UNAVAILABLE
    }

    /**
     * 按所有权令牌释放预约（呼叫未发起/失败时补偿）。
     *
     * 存储层**无法区分**"键不存在"与"token 不匹配"以外的语义：
     * 这里对两者都先调用比较删除，再用一次轻量查询区分 NOT_FOUND 与 TOKEN_MISMATCH，
     * 以免把"占位已过期"误报成 403。
     */
    public ReleaseResult release(String tenantId, String subject, String token) {
        Objects.requireNonNull(tenantId, "tenantId cannot be null");
        Objects.requireNonNull(subject, "subject cannot be null");
        if (tenantId.isBlank() || subject.isBlank()) {
            throw new IllegalArgumentException("tenantId/subject cannot be blank");
        }
        if (token == null || token.isBlank()) {
            return ReleaseResult.TOKEN_MISMATCH;
        }
        String key = key(tenantId, subject);
        try {
            if (store.releaseIfTokenMatches(key, token)) {
                return ReleaseResult.RELEASED;
            }
            // 比较删除失败：要么占位已不存在，要么 token 不属于调用方
            return store.exists(key) ? ReleaseResult.TOKEN_MISMATCH : ReleaseResult.NOT_FOUND;
        } catch (RuntimeException e) {
            logErrorThrottled(key, e);
            return ReleaseResult.UNAVAILABLE;
        }
    }

    /**
     * 强制释放（管理员）。绕过所有权，仅供受权的运维入口调用。
     *
     * @return true = 已释放；false = 存储不可用（保守保留占位）
     */
    public boolean forceRelease(String tenantId, String subject) {
        Objects.requireNonNull(tenantId, "tenantId cannot be null");
        Objects.requireNonNull(subject, "subject cannot be null");
        if (tenantId.isBlank() || subject.isBlank()) {
            throw new IllegalArgumentException("tenantId/subject cannot be blank");
        }
        String key = key(tenantId, subject);
        try {
            store.release(key);
            return true;
        } catch (RuntimeException e) {
            logErrorThrottled(key, e);
            return false;
        }
    }

    /**
     * 兼容旧调用：无条件释放。
     *
     * @deprecated 绕过所有权校验（F-3 的缺陷本身），新代码请用
     *             {@link #release(String, String, String)} 或 {@link #forceRelease}
     */
    @Deprecated
    public boolean release(String tenantId, String subject) {
        return forceRelease(tenantId, subject);
    }

    private void logErrorThrottled(String key, RuntimeException e) {
        long now = System.currentTimeMillis();
        long last = lastErrorLogAt.get();
        if (now - last < ERROR_LOG_INTERVAL_MILLIS || !lastErrorLogAt.compareAndSet(last, now)) {
            log.trace("冷却查询失败（已节流）：key={} cause={}", key, e.toString());
            return;
        }
        log.warn("冷却查询失败，按不放行处理（fail-closed）：key={} cause={}",
                key, e.getClass().getSimpleName());
    }

    private static String key(String tenantId, String subject) {
        return "cooldown:" + escape(tenantId) + ":" + escape(subject);
    }

    private static String escape(String value) {
        return value.replace("%", "%25").replace(":", "%3A");
    }
}
