package com.aegis.infrastructure.time;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Component;

/**
 * 以数据库时钟为权威的时间源（N-1）
 *
 * 每次取时间都问一次数据库（`SELECT CURRENT_TIMESTAMP`）。代价是一次轻量查询，
 * 换来的是多实例口径一致：所有实例看到的是同一个时钟，租约不会因为某台机器慢 3 秒
 * 就提前被别人抢走。
 *
 * 只用于**租约/过期判断**这类一致性敏感的场景；纯展示时间或耗时统计仍用应用时钟
 * （耗时统计用 `System.nanoTime()`，不受时钟回拨影响）。
 */
@Component
public class DatabaseClock implements ClockSource {

    @PersistenceContext
    private EntityManager entityManager;

    @Override
    public Instant now() {
        Object value = entityManager.createNativeQuery("select current_timestamp").getSingleResult();
        return toInstant(value);
    }

    /**
     * 不同驱动/JPA 版本返回的类型不一样，逐个处理；无法识别时**明确失败**，
     * 不要猜一个时间出来（猜错等于悄悄退回应用时钟）。
     */
    static Instant toInstant(Object value) {
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof OffsetDateTime offsetDateTime) {
            return offsetDateTime.toInstant();
        }
        if (value instanceof LocalDateTime localDateTime) {
            // MySQL DATETIME 无时区：JDBC 已配置 serverTimezone=UTC，按 UTC 解释
            return localDateTime.toInstant(ZoneOffset.UTC);
        }
        throw new IllegalStateException("无法把数据库时间转换为 Instant: "
                + (value == null ? "null" : value.getClass().getName()));
    }
}
