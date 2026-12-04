package com.aegis.infrastructure.limiter;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * 常用限流窗口构造器
 *
 * 把"业务日界"留在业务层：日窗口是本地零点（含时区/夏令时），不是 UTC 零点。
 * 限流器只按给定窗口开区间计数，因此不会在跨时区的租户间串口径。
 */
public final class FrequencyWindows {

    private FrequencyWindows() {
    }

    /**
     * 自然日窗口：[当天 00:00, 次日 00:00)
     *
     * @param date 业务日期（按 {@code zone} 解释）
     */
    public static FrequencyRule daily(String dimension, int limit, LocalDate date, ZoneId zone) {
        ZonedDateTime start = date.atStartOfDay(zone);
        return new FrequencyRule(dimension, limit, start.toInstant(), start.plusDays(1).toInstant());
    }

    /**
     * 分区窗口：[当天零点 + n*length, +length)，按本地零点对齐切分
     *
     * 用于"M 小时 K 次"：例如 length=3h 时窗口为 00-03、03-06……。
     * 注意这是**分区**而非滚动窗口（滚动窗口需跨桶读取，成本更高）；
     * 分区窗口的已知代价：跨窗口边界的连续两次呼叫可能各自计入不同窗口。
     */
    public static FrequencyRule block(String dimension, int limit, ZonedDateTime moment,
                                      java.time.Duration length) {
        if (length == null || length.isZero() || length.isNegative()) {
            throw new IllegalArgumentException("length must be positive");
        }
        ZonedDateTime dayStart = moment.truncatedTo(java.time.temporal.ChronoUnit.DAYS);
        long index = java.time.Duration.between(dayStart, moment).dividedBy(length);
        ZonedDateTime start = dayStart.plus(length.multipliedBy(index));
        return new FrequencyRule(dimension, limit, start.toInstant(), start.plus(length).toInstant());
    }

    /**
     * 自然小时窗口：[该小时整点, 下一小时整点)
     */
    public static FrequencyRule hourly(String dimension, int limit, ZonedDateTime moment) {
        ZoneId zone = moment.getZone();
        Instant start = moment.truncatedTo(java.time.temporal.ChronoUnit.HOURS)
                .toInstant();
        // 用 ZonedDateTime 推进一小时，避开夏令时切换导致的固定 3600 秒偏差
        Instant end = ZonedDateTime.ofInstant(start, zone).plusHours(1).toInstant();
        return new FrequencyRule(dimension, limit, start, end);
    }
}
