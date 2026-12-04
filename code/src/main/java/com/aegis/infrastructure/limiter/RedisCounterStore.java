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
            throw new IllegalStateException("redis returned null count for key " + key);
        }
        return count;
    }
}
