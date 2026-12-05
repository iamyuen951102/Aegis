package com.aegis.infrastructure.limiter;

import java.time.Duration;
import java.util.Objects;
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
     * 若后续呼叫未发起/被下游拒绝，调用方应调用 {@link #release} 释放；
     * 否则键会在 {@code minInterval} 到期后自然释放。宁可保守占位，也不放行高频重拨。
     *
     * @return true = 允许本次外呼（并占位）；false = 仍在冷却中或存储不可用
     */
    public boolean reserve(String tenantId, String subject, Duration minInterval) {
        Objects.requireNonNull(tenantId, "tenantId cannot be null");
        Objects.requireNonNull(subject, "subject cannot be null");
        if (tenantId.isBlank() || subject.isBlank()) {
            throw new IllegalArgumentException("tenantId/subject cannot be blank");
        }
        if (minInterval == null || minInterval.isZero() || minInterval.isNegative()) {
            throw new IllegalArgumentException("minInterval must be positive");
        }
        String key = "cooldown:" + escape(tenantId) + ":" + escape(subject);
        try {
            return store.markIfAbsent(key, minInterval);
        } catch (RuntimeException e) {
            logErrorThrottled(key, e);
            return false;
        }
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
     * 释放预约（呼叫未发起/失败时补偿）。
     *
     * @return true = 已释放；false = 存储不可用（保守保留占位，不放大重拨风险）
     */
    public boolean release(String tenantId, String subject) {
        Objects.requireNonNull(tenantId, "tenantId cannot be null");
        Objects.requireNonNull(subject, "subject cannot be null");
        if (tenantId.isBlank() || subject.isBlank()) {
            throw new IllegalArgumentException("tenantId/subject cannot be blank");
        }
        String key = "cooldown:" + escape(tenantId) + ":" + escape(subject);
        try {
            store.release(key);
            return true;
        } catch (RuntimeException e) {
            logErrorThrottled(key, e);
            return false;
        }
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

    private static String escape(String value) {
        return value.replace("%", "%25").replace(":", "%3A");
    }
}
