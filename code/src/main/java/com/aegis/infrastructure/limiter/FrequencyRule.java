package com.aegis.infrastructure.limiter;

import java.time.Instant;

/**
 * 一条限流规则（维度 + 阈值 + 统计窗口）
 *
 * 窗口由调用方给出：**业务日界是本地零点还是 UTC 零点，属于业务口径**，
 * 不应由限流器猜。常见窗口用 {@link FrequencyWindows#daily} / {@link FrequencyWindows#hourly} 构造。
 *
 * @param dimension   维度名（如 DAILY_CALL / HOURLY_CALL / PER_CASE）
 * @param limit       允许的最大次数（&gt;= 0）
 * @param windowStart 窗口起点（含）
 * @param windowEnd   窗口终点（不含），必须晚于起点
 */
public record FrequencyRule(String dimension, int limit, Instant windowStart, Instant windowEnd) {

    public FrequencyRule {
        if (dimension == null || dimension.isBlank()) {
            throw new IllegalArgumentException("dimension cannot be blank");
        }
        if (limit < 0) {
            throw new IllegalArgumentException("limit cannot be negative");
        }
        if (windowStart == null || windowEnd == null) {
            throw new IllegalArgumentException("window bounds cannot be null");
        }
        if (!windowEnd.isAfter(windowStart)) {
            throw new IllegalArgumentException("windowEnd must be after windowStart");
        }
        dimension = dimension.trim();
    }

    /** 窗口长度（秒，向上取整；永远 &gt;= 1） */
    public long windowSeconds() {
        long seconds = windowEnd.getEpochSecond() - windowStart.getEpochSecond();
        return Math.max(1L, seconds);
    }
}
