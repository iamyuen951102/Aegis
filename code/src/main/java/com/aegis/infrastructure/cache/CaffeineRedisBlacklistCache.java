package com.aegis.infrastructure.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.stats.CacheStats;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 两级黑名单缓存：Caffeine（L1，默认 5 分钟）+ Redis 集合（L2，默认 1 小时）
 *
 * 读写策略：
 * - 读：L1 -> L2 -> 回填 L1；L2 异常返回 {@link BlacklistState#UNKNOWN} 且**不缓存**；
 * - 写（预加载/失效）：先写 L2，成功后再清该租户的 L1 —— 顺序不能反，
 *   否则"先清 L1、写 L2 失败"会让后续 5 分钟内的查询按旧名单判定。
 *
 * 为什么 CLEAR 也进 L1：这就是穿透保护。陌生号码持续打进来时，每条查询都不该穿透到 Redis；
 * 负缓存 5 分钟足够挡住"同一个号码反复查"的场景，又能保证新拉黑的号码最多 5 分钟内生效
 * （预加载会主动清 L1，因此正常运维路径下是"立即生效"）。
 */
class CaffeineRedisBlacklistCache implements BlacklistCache {

    private static final Logger log = LoggerFactory.getLogger(CaffeineRedisBlacklistCache.class);

    /** 降级日志节流：Redis 故障时避免每帧一条 WARN */
    private static final long DEGRADE_LOG_INTERVAL_MILLIS = 60_000L;

    private final BlacklistStore store;
    private final Cache<Key, BlacklistState> l1;
    private final LongAdder l2Responses = new LongAdder();
    private final LongAdder unknown = new LongAdder();
    private final LongAdder blockedHits = new LongAdder();
    private final AtomicLong lastDegradeLogAtMillis = new AtomicLong();

    CaffeineRedisBlacklistCache(BlacklistStore store, int maxSize, Duration l1Ttl) {
        this.store = Objects.requireNonNull(store, "store cannot be null");
        if (maxSize <= 0) {
            throw new IllegalArgumentException("maxSize must be positive");
        }
        if (l1Ttl == null || l1Ttl.isZero() || l1Ttl.isNegative()) {
            throw new IllegalArgumentException("l1Ttl must be positive");
        }
        this.l1 = Caffeine.newBuilder()
                .maximumSize(maxSize)
                .expireAfterWrite(l1Ttl)
                .recordStats()
                .build();
    }

    @Override
    public BlacklistState lookup(String tenantId, String subjectId) {
        Key key = new Key(requireText(tenantId, "tenantId"), requireText(subjectId, "subjectId"));
        BlacklistState cached = l1.getIfPresent(key);
        if (cached != null) {
            return cached;
        }
        try {
            BlacklistState state = store.isMember(key.tenantId(), key.subjectId())
                    ? BlacklistState.BLOCKED
                    : BlacklistState.CLEAR;
            l1.put(key, state);
            l2Responses.increment();
            if (state == BlacklistState.BLOCKED) {
                blockedHits.increment();
            }
            return state;
        } catch (RuntimeException e) {
            // 不缓存 UNKNOWN：Redis 秒级恢复时不应该继续误判 5 分钟
            unknown.increment();
            logDegraded(key, e);
            return BlacklistState.UNKNOWN;
        }
    }

    @Override
    public void preload(String tenantId, java.util.Collection<String> subjectIds) {
        String id = requireText(tenantId, "tenantId");
        Objects.requireNonNull(subjectIds, "subjectIds cannot be null");
        Set<String> cleaned = new LinkedHashSet<>();
        for (String subjectId : subjectIds) {
            if (subjectId != null && !subjectId.isBlank()) {
                cleaned.add(subjectId.trim());
            }
        }
        // 写路径失败必须让调用方知道（运维可重试），不能像读路径那样降级
        store.replace(id, cleaned);
        evictTenant(id);
        log.info("黑名单预加载完成：tenant={} subjects={}", id, cleaned.size());
    }

    @Override
    public void invalidate(String tenantId) {
        String id = requireText(tenantId, "tenantId");
        store.delete(id);
        evictTenant(id);
        log.info("黑名单已失效：tenant={}", id);
    }

    @Override
    public BlacklistStats stats() {
        CacheStats l1Stats = l1.stats();
        long l1Hits = l1Stats.hitCount();
        long l1Misses = l1Stats.missCount();
        long l2 = l2Responses.sum();
        long total = l1Hits + l1Misses;
        double hitRate = total == 0 ? 0.0 : Math.round((l1Hits + l2) * 10000.0 / total) / 10000.0;
        return new BlacklistStats(l1Hits, l2, l1Misses, unknown.sum(), blockedHits.sum(), hitRate);
    }

    private void evictTenant(String tenantId) {
        l1.asMap().keySet().removeIf(key -> key.tenantId().equals(tenantId));
    }

    private void logDegraded(Key key, RuntimeException e) {
        long now = System.currentTimeMillis();
        long last = lastDegradeLogAtMillis.get();
        if (now - last < DEGRADE_LOG_INTERVAL_MILLIS || !lastDegradeLogAtMillis.compareAndSet(last, now)) {
            log.debug("黑名单查询降级（已节流）：tenant={} subject={} cause={}",
                    key.tenantId(), key.subjectId(), e.toString());
            return;
        }
        log.warn("黑名单查询降级（返回 UNKNOWN，{} 秒内只记一条）：tenant={} subject={} cause={}",
                DEGRADE_LOG_INTERVAL_MILLIS / 1000, key.tenantId(), key.subjectId(), e.toString());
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
