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
 * 两级黑名单缓存：读/写路径语义用内存替身穷举
 *
 * 四个容易做错的口径（都在这里钉死）：
 * 1. CLEAR 必须进 L1（否则陌生号码每次都穿透 Redis）；
 * 2. UNKNOWN **不**进 L1（一次抖动/未加载不能污染后续判断）；
 * 3. 预加载/失效必须先写 L2、再递增版本、最后清 L1；
 * 4. blockedHits 必须包含 L1 命中（否则红线拦截量被系统性低估）。
 */
class CaffeineRedisBlacklistCacheTest {

    private static CaffeineRedisBlacklistCache cache(FakeStore store) {
        return new CaffeineRedisBlacklistCache(store, 1000, Duration.ofMinutes(5), Duration.ofSeconds(60));
    }

    @Test
    void blocksMembersAndServesFromL1() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        cache.preload("t1", List.of("p1"));

        assertEquals(BlacklistState.BLOCKED, cache.lookup("t1", "p1"));
        assertEquals(BlacklistState.BLOCKED, cache.lookup("t1", "p1"));

        assertEquals(1, store.lookupCalls.get(), "第二次查询应由 L1 命中");
        assertEquals(2, cache.stats().blockedHits(), "blockedHits 必须含 L1 命中");
    }

    @Test
    void clearResultIsNegativelyCachedToStopPenetration() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        cache.preload("t1", List.of());

        assertEquals(BlacklistState.CLEAR, cache.lookup("t1", "stranger"));
        assertEquals(BlacklistState.CLEAR, cache.lookup("t1", "stranger"));

        assertEquals(1, store.lookupCalls.get(), "CLEAR 也进 L1，避免陌生号码每次穿透 Redis");
    }

    @Test
    void storeFailureReturnsUnknownAndIsNotCached() {
        FakeStore store = new FakeStore();
        store.fail = true;
        CaffeineRedisBlacklistCache cache = cache(store);

        assertEquals(BlacklistState.UNKNOWN, cache.lookup("t1", "p1"));
        assertEquals(BlacklistState.UNKNOWN, cache.lookup("t1", "p1"));

        assertEquals(2, store.lookupCalls.get(), "UNKNOWN 不缓存，恢复后应能重新判定");
        assertEquals(2, cache.stats().unknown());
    }

    @Test
    void notLoadedTenantIsUnknownInsteadOfClear() {
        FakeStore store = new FakeStore();
        // 不调用 preload：名单未加载
        CaffeineRedisBlacklistCache cache = cache(store);

        assertEquals(BlacklistState.UNKNOWN, cache.lookup("t1", "p1"), "名单未加载不能当成不在名单里");
        assertEquals(BlacklistState.UNKNOWN, cache.lookup("t1", "p1"));
        assertEquals(2, store.lookupCalls.get(), "UNKNOWN 不缓存");
    }

    @Test
    void preloadTakesEffectImmediatelyByDroppingStaleL1() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        cache.preload("t1", List.of());
        assertEquals(BlacklistState.CLEAR, cache.lookup("t1", "p1"));

        cache.preload("t1", List.of("p1"));

        assertEquals(BlacklistState.BLOCKED, cache.lookup("t1", "p1"), "预加载后应立刻生效");
    }

    @Test
    void preloadingEmptyListClearsTenantBlacklistButStaysLoaded() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        cache.preload("t1", List.of("p1"));
        assertEquals(BlacklistState.BLOCKED, cache.lookup("t1", "p1"));

        cache.preload("t1", List.of());

        assertEquals(BlacklistState.CLEAR, cache.lookup("t1", "p1"), "已加载的空名单 = CLEAR，而不是 UNKNOWN");
    }

    @Test
    void invalidateClearsBothLayersAndReturnsToUnknown() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        cache.preload("t1", List.of("p1"));
        assertEquals(BlacklistState.BLOCKED, cache.lookup("t1", "p1"));

        cache.invalidate("t1");

        assertEquals(BlacklistState.UNKNOWN, cache.lookup("t1", "p1"), "撤销后不再是 CLEAR（不知道）");
    }

    @Test
    void invalidateIsTenantScoped() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        cache.preload("t1", List.of("p1"));
        cache.preload("t2", List.of("p1"));

        cache.invalidate("t1");

        assertEquals(BlacklistState.UNKNOWN, cache.lookup("t1", "p1"));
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
    void statsExposeCacheHitRateSeparatelyFromServeRate() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        cache.preload("t1", List.of("p1"));

        cache.lookup("t1", "p1");        // L1 miss -> L2 BLOCKED
        cache.lookup("t1", "p1");        // L1 hit
        cache.lookup("t1", "p2");        // L1 miss -> L2 CLEAR
        cache.lookup("t1", "p2");        // L1 hit

        BlacklistStats stats = cache.stats();
        assertEquals(2, stats.l1Hits());
        assertEquals(2, stats.l1Misses());
        assertEquals(2, stats.l2Responses());
        assertEquals(0, stats.unknown());
        assertEquals(2, stats.blockedHits(), "L2 一次 + L1 一次命中 BLOCKED");
        assertEquals(0.5, stats.l1HitRate(), "真正的缓存命中率 = 2/4");
        assertEquals(1.0, stats.hitRate(), "服务率（含 L2）= 4/4，不能用来证明缓存有效");
    }

    @Test
    void trimsIdentifiersSoPaddedIdsShareCacheEntry() {
        FakeStore store = new FakeStore();
        CaffeineRedisBlacklistCache cache = cache(store);
        cache.preload("t1", List.of("p1"));

        assertEquals(BlacklistState.BLOCKED, cache.lookup(" t1 ", " p1 "));
        assertEquals(1, store.lookupCalls.get());
    }

    @Test
    void preloadDropsBlankSubjectsButWarns() {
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
                () -> new CaffeineRedisBlacklistCache(store, 0, Duration.ofMinutes(5), Duration.ofSeconds(60)));
        assertThrows(IllegalArgumentException.class,
                () -> new CaffeineRedisBlacklistCache(store, 10, Duration.ZERO, Duration.ofSeconds(60)));
        assertThrows(IllegalArgumentException.class,
                () -> new CaffeineRedisBlacklistCache(store, 10, Duration.ofMinutes(5), Duration.ZERO));
        assertThrows(NullPointerException.class,
                () -> new CaffeineRedisBlacklistCache(null, 10, Duration.ofMinutes(5), Duration.ofSeconds(60)));
    }

    /** 内存集合替身：可整体故障；未 preload 的租户返回 UNKNOWN（模拟 loaded 标记缺失） */
    private static final class FakeStore implements BlacklistStore {

        private final Map<String, Set<String>> sets = new ConcurrentHashMap<>();
        private final AtomicInteger lookupCalls = new AtomicInteger();
        private volatile boolean fail;

        @Override
        public BlacklistState lookup(String tenantId, String subjectId) {
            lookupCalls.incrementAndGet();
            if (fail) {
                throw new IllegalStateException("redis down");
            }
            Set<String> set = sets.get(tenantId);
            if (set == null) {
                return BlacklistState.UNKNOWN;
            }
            return set.contains(subjectId) ? BlacklistState.BLOCKED : BlacklistState.CLEAR;
        }

        @Override
        public void replace(String tenantId, Collection<String> subjectIds) {
            if (fail) {
                throw new IllegalStateException("redis down");
            }
            sets.put(tenantId, new LinkedHashSet<>(new HashSet<>(subjectIds)));
        }

        @Override
        public void add(String tenantId, Collection<String> subjectIds) {
            if (fail) {
                throw new IllegalStateException("redis down");
            }
            sets.computeIfAbsent(tenantId, ignored -> new LinkedHashSet<>()).addAll(subjectIds);
        }

        @Override
        public void remove(String tenantId, Collection<String> subjectIds) {
            if (fail) {
                throw new IllegalStateException("redis down");
            }
            Set<String> set = sets.get(tenantId);
            if (set != null) {
                set.removeAll(subjectIds);
            }
        }

        @Override
        public Collection<String> members(String tenantId) {
            return sets.getOrDefault(tenantId, Set.of());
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
