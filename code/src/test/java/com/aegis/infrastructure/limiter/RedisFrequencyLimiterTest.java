package com.aegis.infrastructure.limiter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 多维度频次限流：判定逻辑用内存替身穷举（不依赖 Redis）
 */
class RedisFrequencyLimiterTest {

    private static final Instant DAY_START = Instant.parse("2026-12-04T00:00:00Z");
    private static final Instant DAY_END = Instant.parse("2026-12-05T00:00:00Z");

    private static FrequencyRule daily(int limit) {
        return new FrequencyRule("DAILY_CALL", limit, DAY_START, DAY_END);
    }

    private static FrequencyRule hourly(int limit, Instant start) {
        return new FrequencyRule("HOURLY_CALL", limit, start, start.plusSeconds(3600));
    }

    @Test
    void allowsUpToLimitThenBlocks() {
        RedisFrequencyLimiter limiter = new RedisFrequencyLimiter(new FakeStore(), "freq");
        FrequencyRule rule = daily(2);

        assertTrue(limiter.check("t1", "c1", List.of(rule)).allowed(), "第 1 次放行");
        assertTrue(limiter.check("t1", "c1", List.of(rule)).allowed(), "第 2 次放行");
        FrequencyDecision third = limiter.check("t1", "c1", List.of(rule));

        assertFalse(third.allowed(), "第 3 次超限");
        assertEquals(List.of("DAILY_CALL"), third.exceededDimensions());
        assertEquals(3, third.outcomes().get(0).count(), "计数包含本次");
    }

    @Test
    void blocksWhenAnyDimensionExceedsEvenIfOthersAreFine() {
        RedisFrequencyLimiter limiter = new RedisFrequencyLimiter(new FakeStore(), "freq");
        FrequencyRule dailyRule = daily(10);
        FrequencyRule hourlyRule = hourly(1, DAY_START);

        assertTrue(limiter.check("t1", "c1", List.of(dailyRule, hourlyRule)).allowed());
        FrequencyDecision second = limiter.check("t1", "c1", List.of(dailyRule, hourlyRule));

        assertFalse(second.allowed());
        assertEquals(List.of("HOURLY_CALL"), second.exceededDimensions());
        // 未超限的维度照常计数（事后能看"哪条规则先破"）
        assertEquals(2, second.outcomes().get(0).count());
        assertEquals(2, second.outcomes().get(1).count());
    }

    @Test
    void zeroLimitBlocksFirstCall() {
        RedisFrequencyLimiter limiter = new RedisFrequencyLimiter(new FakeStore(), "freq");

        FrequencyDecision decision = limiter.check("t1", "c1", List.of(daily(0)));

        assertFalse(decision.allowed());
        assertEquals(1, decision.outcomes().get(0).count());
    }

    @Test
    void differentWindowsUseIndependentCounters() {
        RedisFrequencyLimiter limiter = new RedisFrequencyLimiter(new FakeStore(), "freq");

        assertTrue(limiter.check("t1", "c1", List.of(daily(1))).allowed());
        assertFalse(limiter.check("t1", "c1", List.of(daily(1))).allowed(), "同一窗口第二次超限");
        // 下一小时是新窗口：计数从 1 开始
        FrequencyDecision nextWindow = limiter.check("t1", "c1", List.of(hourly(1, DAY_START.plusSeconds(3600))));
        assertTrue(nextWindow.allowed());
        assertEquals(1, nextWindow.outcomes().get(0).count());
    }

    @Test
    void differentCasesUseIndependentCounters() {
        RedisFrequencyLimiter limiter = new RedisFrequencyLimiter(new FakeStore(), "freq");
        FrequencyRule rule = daily(1);

        assertTrue(limiter.check("t1", "c1", List.of(rule)).allowed());
        assertTrue(limiter.check("t1", "c2", List.of(rule)).allowed(), "不同案件互不影响");
    }

    @Test
    void storeFailureFallsBackToAllowAndMarksDegraded() {
        FakeStore broken = new FakeStore();
        broken.failAll = true;
        RedisFrequencyLimiter limiter = new RedisFrequencyLimiter(broken, "freq");

        FrequencyDecision decision = limiter.check("t1", "c1", List.of(daily(1)));

        assertTrue(decision.allowed(), "Redis 不可用时放行（fail-open）");
        assertTrue(decision.degraded());
        assertTrue(decision.outcomes().get(0).degraded());
        assertEquals(-1, decision.outcomes().get(0).count(), "降级时 count=-1，明确表示计数不可用");
    }

    @Test
    void degradationOfOneDimensionDoesNotAffectTheOther() {
        FakeStore partiallyBroken = new FakeStore();
        partiallyBroken.failForDimension = "HOURLY_CALL";
        RedisFrequencyLimiter limiter = new RedisFrequencyLimiter(partiallyBroken, "freq");
        FrequencyRule dailyRule = daily(1);
        FrequencyRule hourlyRule = hourly(1, DAY_START);

        FrequencyDecision first = limiter.check("t1", "c1", List.of(dailyRule, hourlyRule));
        FrequencyDecision second = limiter.check("t1", "c1", List.of(dailyRule, hourlyRule));

        assertTrue(first.allowed());
        assertTrue(first.degraded());
        assertFalse(first.outcomes().get(0).degraded(), "日维度正常");
        assertTrue(first.outcomes().get(1).degraded(), "小时维度降级");
        assertFalse(second.allowed(), "正常维度仍然生效（日维度第 2 次超限）");
    }

    @Test
    void keyEscapesDelimiterInSegments() {
        FakeStore store = new FakeStore();
        RedisFrequencyLimiter limiter = new RedisFrequencyLimiter(store, "freq");

        limiter.check("t:1", "c:1", List.of(daily(5)));

        String key = store.counts.keySet().iterator().next();
        assertTrue(key.startsWith("freq:t%3A1:c%3A1:DAILY_CALL:"), "冒号必须转义，避免拆错键结构: " + key);
    }

    @Test
    void trimsTenantAndCaseSoPaddedIdsShareCounter() {
        FakeStore store = new FakeStore();
        RedisFrequencyLimiter limiter = new RedisFrequencyLimiter(store, "freq");
        FrequencyRule rule = daily(1);

        assertTrue(limiter.check(" t1 ", " c1 ", List.of(rule)).allowed());

        assertEquals("freq:t1:c1:DAILY_CALL:" + DAY_START.getEpochSecond(),
                store.counts.keySet().iterator().next());
        assertFalse(limiter.check("t1", "c1", List.of(rule)).allowed(), "trim 后应命中同一个计数");
    }

    @Test
    void keyCarriesWindowStartSoRedisSeesBuckets() {
        FakeStore store = new FakeStore();
        RedisFrequencyLimiter limiter = new RedisFrequencyLimiter(store, "freq");

        limiter.check("t1", "c1", List.of(daily(5)));

        Set<String> keys = store.counts.keySet();
        assertEquals(1, keys.size());
        String key = keys.iterator().next();
        assertTrue(key.startsWith("freq:t1:c1:DAILY_CALL:"), "键格式: " + key);
        assertTrue(key.endsWith(String.valueOf(DAY_START.getEpochSecond())), "窗口起点进键: " + key);
    }

    @Test
    void rejectsInvalidInputs() {
        RedisFrequencyLimiter limiter = new RedisFrequencyLimiter(new FakeStore(), "freq");

        assertThrows(IllegalArgumentException.class, () -> limiter.check(" ", "c1", List.of(daily(1))));
        assertThrows(IllegalArgumentException.class, () -> limiter.check("t1", " ", List.of(daily(1))));
        assertThrows(IllegalArgumentException.class, () -> limiter.check("t1", "c1", List.of()));
        assertThrows(NullPointerException.class, () -> limiter.check("t1", "c1", null));
        assertThrows(IllegalArgumentException.class,
                () -> new FrequencyRule(" ", 1, DAY_START, DAY_END));
        assertThrows(IllegalArgumentException.class,
                () -> new FrequencyRule("D", -1, DAY_START, DAY_END));
        assertThrows(IllegalArgumentException.class,
                () -> new FrequencyRule("D", 1, DAY_END, DAY_START));
        assertThrows(IllegalArgumentException.class,
                () -> new FrequencyRule("D", 1, DAY_START, DAY_START));
        assertThrows(IllegalArgumentException.class, () -> new RedisFrequencyLimiter(new FakeStore(), " "));
        assertThrows(NullPointerException.class, () -> new RedisFrequencyLimiter(null, "freq"));
    }

    @Test
    void subSecondWindowStillGetsAtLeastOneSecondTtl() {
        FrequencyRule rule = new FrequencyRule("TIGHT", 1, DAY_START, DAY_START.plusMillis(500));

        assertEquals(1, rule.windowSeconds());
    }

    @Test
    void windowsHelperUsesBusinessZoneBoundaries() {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        LocalDate date = LocalDate.of(2026, 12, 4);

        FrequencyRule dailyRule = FrequencyWindows.daily("DAILY_CALL", 5, date, zone);
        assertEquals(ZonedDateTime.of(2026, 12, 4, 0, 0, 0, 0, zone).toInstant(), dailyRule.windowStart());
        assertEquals(ZonedDateTime.of(2026, 12, 5, 0, 0, 0, 0, zone).toInstant(), dailyRule.windowEnd());

        ZonedDateTime at = ZonedDateTime.of(2026, 12, 4, 13, 45, 30, 0, zone);
        FrequencyRule hourlyRule = FrequencyWindows.hourly("HOURLY_CALL", 3, at);
        assertEquals(ZonedDateTime.of(2026, 12, 4, 13, 0, 0, 0, zone).toInstant(), hourlyRule.windowStart());
        assertEquals(ZonedDateTime.of(2026, 12, 4, 14, 0, 0, 0, zone).toInstant(), hourlyRule.windowEnd());
    }

    /** 内存计数器：可整体故障、也可只让某个维度故障 */
    private static final class FakeStore implements CounterStore {

        private final Map<String, Long> counts = new HashMap<>();
        private boolean failAll;
        private String failForDimension;

        @Override
        public long incrementAndExpire(String key, long ttlSeconds) {
            if (failAll || (failForDimension != null && key.contains(":" + failForDimension + ":"))) {
                throw new IllegalStateException("redis down");
            }
            return counts.merge(key, 1L, Long::sum);
        }
    }
}
