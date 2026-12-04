package com.aegis.infrastructure.limiter;

import java.util.List;
import java.util.Objects;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Redis 计数器实现
 *
 * 用一段 Lua 把 INCR 与 EXPIRE 合成一个原子操作，原因：
 * 若分开执行，INCR 成功而 EXPIRE 失败（网络抖动/客户端超时）会留下**永不过期**的键，
 * 该窗口的计数此后一直累积，限流从"每分钟 3 次"变成"永久只允许 3 次"。
 * Lua 里同时兜住"键没有 TTL"的历史脏数据（`TTL < 0` 时补一次 EXPIRE）。
 *
 * 过期时间 = 窗口长度 + grace：窗口结束后仍保留 grace 秒，避免"窗口末尾写入、
 * 下一秒就被清空"的竞态；grace 由配置给出，默认 60 秒。
 *
 * 失败边界（有意为之）：
 * - 脚本**整体**原子执行；执行期异常（连接中断、集群切换、脚本错误）一律上抛，
 *   由 {@link RedisFrequencyLimiter} 按 fail-open 降级 —— 不会出现"计了数但没设 TTL"的中间态；
 * - Redis 侧内存淘汰（maxmemory-policy）可能把计数键挤掉：计数回到 1，效果是**放宽**限流，
 *   与降级方向一致，可接受；需要严格计数时应给该实例配置 noeviction 或独立实例。
 */
class RedisCounterStore implements CounterStore {

    /**
     * KEYS[1]=计数键，ARGV[1]=TTL 秒
     *
     * 返回自增后的计数；TTL 只在首次计数或键缺失 TTL 时设置。
     */
    private static final RedisScript<Long> INCREMENT_SCRIPT = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 or redis.call('TTL', KEYS[1]) < 0 then
              redis.call('EXPIRE', KEYS[1], ARGV[1])
            end
            return count
            """, Long.class);

    private final StringRedisTemplate redis;
    private final long ttlGraceSeconds;

    RedisCounterStore(StringRedisTemplate redis, long ttlGraceSeconds) {
        this.redis = Objects.requireNonNull(redis, "redis cannot be null");
        if (ttlGraceSeconds < 0) {
            throw new IllegalArgumentException("ttlGraceSeconds cannot be negative");
        }
        this.ttlGraceSeconds = ttlGraceSeconds;
    }

    @Override
    public long incrementAndExpire(String key, long ttlSeconds) {
        long ttl = Math.max(1L, ttlSeconds) + ttlGraceSeconds;
        Long count = redis.execute(INCREMENT_SCRIPT, List.of(key), ttl);
        if (count == null) {
            // 脚本返回 null 说明命令未被正常执行（连接被中断等）：让上层按降级处理
            throw new IllegalStateException("Redis script returned null for key " + key
                    + " - possible connection interruption, cluster failover or script error");
        }
        return count;
    }
}
