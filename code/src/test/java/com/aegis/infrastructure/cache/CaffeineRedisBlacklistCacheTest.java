package com.aegis.infrastructure.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * 两级黑名单缓存：读路径/写路径语义用内存替身穷举
 *
 * 重点不是"Caffeine 能缓存"，而是三个容易做错的口径：
 * 1. CLEAR 必须进 L1（否则陌生号码每次都穿透到 Redis）；
 * 2. UNKNOWN 必须**不**进 L1（一次抖动不能污染后续 5 分钟）；
 * 3. 预加载/失效必须先写 L2 再清 L1（顺序反了会按旧名单判定）。
 */
class CaffeineRedisBlacklistCacheTest {

    private static CaffeineRedisBlacklistCache cache(FakeStore store) {
        return new CaffeineRedisBlacklistCache(store, 1000, Duration.ofMinutes(5));
    }

    @Test
    void blocksMembersAndServesFromL1() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        cache.preload("t1", List.of("p1"));

        assertEquals(BlacklistState.BLOCKED, cache.lookup("t1", "p1"));
        assertEquals(BlacklistState.BLOCKED, cache.lookup("t1", "p1"));

        assertEquals(1, store.isMemberCalls.get(), "第二次查询应由 L1 命中");
    }

    @Test
    void clearResultIsNegativelyCachedToStopPenetration() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);

        assertEquals(BlacklistState.CLEAR, cache.lookup("t1", "stranger"));
        assertEquals(BlacklistState.CLEAR, cache.lookup("t1", "stranger"));

        assertEquals(1, store.isMemberCalls.get(), "CLEAR 也进 L1，避免陌生号码每次穿透 Redis");
    }

    @Test
    void storeFailureReturnsUnknownAndIsNotCached() {
        FakeStore store = new FakeStore();
        store.fail = true;
        CaffeineRedisBlacklistCache cache = cache(store);

        assertEquals(BlacklistState.UNKNOWN, cache.lookup("t1", "p1"));
        assertEquals(BlacklistState.UNKNOWN, cache.lookup("t1", "p1"));

        assertEquals(2, store.isMemberCalls.get(), "UNKNOWN 不缓存，恢复后应能重新判定");
        assertEquals(2, cache.stats().unknown());
    }

    @Test
    void preloadTakesEffectImmediatelyByDroppingStaleL1() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        assertEquals(BlacklistState.CLEAR, cache.lookup("t1", "p1"));

        cache.preload("t1", List.of("p1"));

        assertEquals(BlacklistState.BLOCKED, cache.lookup("t1", "p1"), "预加载后应立刻生效");
    }

    @Test
    void preloadingEmptyListClearsTenantBlacklist() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        cache.preload("t1", List.of("p1"));
        assertEquals(BlacklistState.BLOCKED, cache.lookup("t1", "p1"));

        cache.preload("t1", List.of());

        assertEquals(BlacklistState.CLEAR, cache.lookup("t1", "p1"));
    }

    @Test
    void invalidateClearsBothLayers() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        cache.preload("t1", List.of("p1"));
        assertEquals(BlacklistState.BLOCKED, cache.lookup("t1", "p1"));

        cache.invalidate("t1");

        assertEquals(BlacklistState.CLEAR, cache.lookup("t1", "p1"));
    }

    @Test
    void invalidateIsTenantScoped() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        cache.preload("t1", List.of("p1"));
        cache.preload("t2", List.of("p1"));

        cache.invalidate("t1");

        assertEquals(BlacklistState.CLEAR, cache.lookup("t1", "p1"));
        assertEquals(BlacklistState.BLOCKED, cache.lookup("t2", "p1"), "其他租户不受影响");
    }

    @Test
    void writeFailurePropagatesAndKeepsOldData() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        cache.preload("t1", List.of("p1"));

        store.fail = true;
        assertThrows(IllegalStateException.class, () -> cache.preload("t1", List.of("p2")),
                "预加载失败必须抛给运维，不能静默");

        store.fail = false;
        assertEquals(BlacklistState.BLOCKED, cache.lookup("t1", "p1"), "旧名单仍然有效（未被误清）");
        assertEquals(BlacklistState.CLEAR, cache.lookup("t1", "p2"));
    }

    @Test
    void statsSeparateL1L2AndUnknown() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        cache.preload("t1", List.of("p1"));

        cache.lookup("t1", "p1");        // L1 miss -> L2 BLOCKED
        cache.lookup("t1", "p1");        // L1 hit
        cache.lookup("t1", "p2");        // L1 miss -> L2 CLEAR
        cache.lookup("t1", "p2");        // L1 hit

        BlacklistStats stats = cache.stats();
        assertEquals(2, stats.l1Hits());
        assertEquals(2, stats.l2Responses());
        assertEquals(2, stats.l1Misses());
        assertEquals(0, stats.unknown());
        assertEquals(1, stats.blockedHits());
        assertEquals(1.0, stats.hitRate(), "缓存服务率应为 100%");
    }

    @Test
    void trimsIdentifiersSoPaddedIdsShareCacheEntry() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        cache.preload("t1", List.of("p1"));

        assertEquals(BlacklistState.BLOCKED, cache.lookup(" t1 ", " p1 "));
        assertEquals(1, store.isMemberCalls.get());
    }

    @Test
    void preloadIgnoresNullAndBlankSubjects() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);

        cache.preload("t1", java.util.Arrays.asList("p1", null, "  "));

        assertEquals(Set.of("p1"), store.sets.get("t1"));
    }

    @Test
    void rejectsInvalidInputs() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);

        assertThrows(IllegalArgumentException.class, () -> cache.lookup(" ", "p1"));
        assertThrows(IllegalArgumentException.class, () -> cache.lookup("t1", " "));
        assertThrows(IllegalArgumentException.class, () -> cache.preload(" ", List.of("p1")));
        assertThrows(NullPointerException.class, () -> cache.preload("t1", null));
        assertThrows(IllegalArgumentException.class, () -> cache.invalidate(" "));
        assertThrows(IllegalArgumentException.class,
                () -> new CaffeineRedisBlacklistCache(store, 0, Duration.ofMinutes(5)));
        assertThrows(IllegalArgumentException.class,
                () -> new CaffeineRedisBlacklistCache(store, 10, Duration.ZERO));
        assertThrows(NullPointerException.class,
                () -> new CaffeineRedisBlacklistCache(null, 10, Duration.ofMinutes(5)));
    }

    /** 内存集合替身：可整体故障 */
    private static final class FakeStore implements BlacklistStore {

        private final Map<String, Set<String>> sets = new ConcurrentHashMap<>();
        private final AtomicInteger isMemberCalls = new AtomicInteger();
        private volatile boolean fail;

        @Override
        public boolean isMember(String tenantId, String subjectId) {
            isMemberCalls.incrementAndGet();
            if (fail) {
                throw new IllegalStateException("redis down");
            }
            return sets.getOrDefault(tenantId, Set.of()).contains(subjectId);
        }

        @Override
        public void replace(String tenantId, Collection<String> subjectIds) {
            if (fail) {
                throw new IllegalStateException("redis down");
            }
            sets.put(tenantId, new LinkedHashSet<>(new HashSet<>(subjectIds)));
        }

        @Override
        public void delete(String tenantId) {
            if (fail) {
                throw new IllegalStateException("redis down");
            }
            sets.remove(tenantId);
        }
    }
}
