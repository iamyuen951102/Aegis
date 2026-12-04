package com.aegis.infrastructure.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.stats.CacheStats;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 两级黑名单缓存：Caffeine（L1）+ Redis 集合（L2）
 *
 * 读路径：L1 -> L2 -> 回填 L1。三态语义：
 * - {@link BlacklistState#BLOCKED}：进 L1（TTL 较长）；
 * - {@link BlacklistState#CLEAR}：**也进 L1**（负缓存 = 穿透保护），但 TTL **更短**；
 * - {@link BlacklistState#UNKNOWN}（存储异常 / 名单未加载）：**不缓存**。
 *
 * 四个刻意的取舍：
 * 1. **CLEAR 的 TTL 短于 BLOCKED**：多实例部署时 `preload` 只清本机 L1，别的节点上
 *    刚拉黑的号码最多还会按 CLEAR 放行一个 CLEAR-TTL（默认 60s）；BLOCKED 不需要这么短。
 * 2. **UNKNOWN 不缓存**：Redis 抖一下就恢复时，不应该继续误判 5 分钟。
 * 3. **写路径先 L2 后 L1 + 版本号**：`preload` 先 `replace` 成功、再递增该租户的 generation、
 *    最后清 L1。读线程在回填前会校验 generation 未变 —— 否则"读旧 L2 -> 被抢占 -> preload 清完
 *    -> 读线程把旧结论塞回 L1"会让新名单失效整整一个 TTL。
 * 4. **写路径失败必须抛**：读路径可以降级（UNKNOWN），写路径静默失败等于"运维以为名单已生效"。
 */
class CaffeineRedisBlacklistCache implements BlacklistCache {

    private static final Logger log = LoggerFactory.getLogger(CaffeineRedisBlacklistCache.class);

    /** 降级日志节流：Redis 故障时避免每帧一条日志 */
    private static final long DEGRADE_LOG_INTERVAL_MILLIS = 60_000L;

    private final BlacklistStore store;
    private final Cache<Key, BlacklistState> l1;
    private final ConcurrentMap<String, AtomicLong> generations = new ConcurrentHashMap<>();
    private final LongAdder l2Responses = new LongAdder();
    private final LongAdder unknown = new LongAdder();
    private final LongAdder blockedHits = new LongAdder();
    private final AtomicLong lastDegradeLogAtMillis = new AtomicLong();

    CaffeineRedisBlacklistCache(BlacklistStore store, int maxSize, Duration blockedTtl, Duration clearTtl) {
        this.store = Objects.requireNonNull(store, "store cannot be null");
        if (maxSize <= 0) {
            throw new IllegalArgumentException("maxSize must be positive");
        }
        requirePositive(blockedTtl, "blockedTtl");
        requirePositive(clearTtl, "clearTtl");
        this.l1 = Caffeine.newBuilder()
                .maximumSize(maxSize)
                .recordStats()
                .expireAfter(new Expiry<Key, BlacklistState>() {
                    @Override
                    public long expireAfterCreate(Key key, BlacklistState value, long currentTime) {
                        return ttlNanosFor(value);
                    }

                    @Override
                    public long expireAfterUpdate(Key key, BlacklistState value, long currentTime,
                                                  long currentDuration) {
                        return ttlNanosFor(value);
                    }

                    @Override
                    public long expireAfterRead(Key key, BlacklistState value, long currentTime,
                                                long currentDuration) {
                        return currentDuration;
                    }
                })
                .build();
        this.blockedTtlNanos = blockedTtl.toNanos();
        this.clearTtlNanos = clearTtl.toNanos();
    }

    private final long blockedTtlNanos;
    private final long clearTtlNanos;

    @Override
    public BlacklistState lookup(String tenantId, String subjectId) {
        Key key = new Key(requireText(tenantId, "tenantId"), requireText(subjectId, "subjectId"));
        BlacklistState cached = l1.getIfPresent(key);
        if (cached != null) {
            if (cached == BlacklistState.BLOCKED) {
                blockedHits.increment();
            }
            return cached;
        }
        long generation = generationOf(key.tenantId()).get();
        BlacklistState state;
        try {
            state = store.lookup(key.tenantId(), key.subjectId());
        } catch (RuntimeException e) {
            unknown.increment();
            logDegraded(key, e);
            return BlacklistState.UNKNOWN;
        }
        if (state == BlacklistState.UNKNOWN) {
            // 名单未加载：同样不缓存，等预加载完成后再判
            unknown.increment();
            return BlacklistState.UNKNOWN;
        }
        // 回填前校验版本：期间发生过 preload/invalidate 就不写 L1，避免旧结论覆盖新名单
        if (generationOf(key.tenantId()).get() == generation) {
            l1.put(key, state);
        }
        if (state == BlacklistState.BLOCKED) {
            blockedHits.increment();
        }
        l2Responses.increment();
        return state;
    }

    @Override
    public void preload(String tenantId, Collection<String> subjectIds) {
        String id = requireText(tenantId, "tenantId");
        Objects.requireNonNull(subjectIds, "subjectIds cannot be null");
        Set<String> cleaned = clean(subjectIds);
        int dropped = subjectIds.size() - cleaned.size();
        if (dropped > 0) {
            // 红线数据的写路径不做静默丢弃：留下痕迹，便于核对上游数据质量
            log.warn("黑名单预加载丢弃空主体：tenant={} dropped={}", id, dropped);
        }
        store.replace(id, cleaned);
        generationOf(id).incrementAndGet();
        evictTenant(id);
        log.info("黑名单预加载完成：tenant={} subjects={}", id, cleaned.size());
    }

    @Override
    public void add(String tenantId, Collection<String> subjectIds) {
        String id = requireText(tenantId, "tenantId");
        Set<String> cleaned = clean(subjectIds);
        if (cleaned.isEmpty()) {
            return;
        }
        store.add(id, cleaned);
        // 立即失效该租户 L1：否则刚拉黑的号码最长还会按 CLEAR 放行一个 CLEAR-TTL
        generationOf(id).incrementAndGet();
        evictTenant(id);
        log.info("黑名单增量加入：tenant={} added={} operator={}", id, cleaned.size(),
                "unknown");
    }

    @Override
    public void remove(String tenantId, Collection<String> subjectIds) {
        String id = requireText(tenantId, "tenantId");
        Set<String> cleaned = clean(subjectIds);
        if (cleaned.isEmpty()) {
            return;
        }
        store.remove(id, cleaned);
        generationOf(id).incrementAndGet();
        evictTenant(id);
        log.info("黑名单移除：tenant={} removed={}", id, cleaned.size());
    }

    @Override
    public Collection<String> list(String tenantId) {
        return store.members(requireText(tenantId, "tenantId"));
    }

    @Override
    public void invalidate(String tenantId) {
        String id = requireText(tenantId, "tenantId");
        store.delete(id);
        generationOf(id).incrementAndGet();
        evictTenant(id);
        log.info("黑名单已失效：tenant={}", id);
    }

    @Override
    public BlacklistStats stats() {
        CacheStats l1Stats = l1.stats();
        long l1Hits = l1Stats.hitCount();
        long l1Misses = l1Stats.missCount();
        long total = l1Hits + l1Misses;
        long l2 = l2Responses.sum();
        double hitRate = total == 0 ? 0.0 : round4((l1Hits + l2) / (double) total);
        double l1HitRate = total == 0 ? 0.0 : round4(l1Hits / (double) total);
        return new BlacklistStats(l1Hits, l1Misses, l2, unknown.sum(), blockedHits.sum(),
                l1HitRate, hitRate);
    }

    // ---------------------------------------------------------------- 内部

    /** CLEAR 用更短的 TTL：多实例下缩短"刚拉黑仍被放行"的窗口 */
    private long ttlNanosFor(BlacklistState state) {
        return state == BlacklistState.CLEAR ? clearTtlNanos : blockedTtlNanos;
    }

    /** 去空白、去重（写路径对空值的处理见 preload 的告警） */
    private static Set<String> clean(Collection<String> subjectIds) {
        Objects.requireNonNull(subjectIds, "subjectIds cannot be null");
        Set<String> cleaned = new LinkedHashSet<>();
        for (String subjectId : subjectIds) {
            if (subjectId != null && !subjectId.isBlank()) {
                cleaned.add(subjectId.trim());
            }
        }
        return cleaned;
    }

    private AtomicLong generationOf(String tenantId) {
        return generations.computeIfAbsent(tenantId, ignored -> new AtomicLong());
    }

    /** 全表扫描（O(max-size)）：只在 preload/invalidate 调用，禁止放进读热路径 */
    private void evictTenant(String tenantId) {
        l1.asMap().keySet().removeIf(key -> key.tenantId().equals(tenantId));
    }

    private void logDegraded(Key key, RuntimeException e) {
        long now = System.currentTimeMillis();
        long last = lastDegradeLogAtMillis.get();
        if (now - last < DEGRADE_LOG_INTERVAL_MILLIS || !lastDegradeLogAtMillis.compareAndSet(last, now)) {
            // 用 trace 而非 debug：生产 com.aegis 是 DEBUG，被节流的每帧一条 debug 等于没节流
            log.trace("黑名单查询降级（已节流）：tenant={} subject={} cause={}",
                    key.tenantId(), key.subjectId(), e.toString());
            return;
        }
        log.warn("黑名单查询降级（返回 UNKNOWN，{} 秒内只记一条）：tenant={} subject={} cause={}",
                DEGRADE_LOG_INTERVAL_MILLIS / 1000, key.tenantId(), key.subjectId(), e.getClass().getSimpleName());
    }

    private static double round4(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }

    private static void requirePositive(Duration duration, String name) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " cannot be blank");
        }
        return value.trim();
    }

    /** L1 键：record 保证不会因拼接分隔符产生歧义 */
    private record Key(String tenantId, String subjectId) {
    }
}
