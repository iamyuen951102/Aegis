package com.aegis.infrastructure.limiter;

import java.time.Duration;
import java.util.Objects;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Redis 冷却标记（SET NX EX）
 *
 * 键：{@code cooldown:<tenant>:<subject>}，值固定 "1"，TTL = 最小呼叫间隔。
 * 返回 null（连接中断/集群切换）视为失败，由上层按 fail-closed 处理。
 */
class RedisCooldownStore implements CooldownStore {

    private final StringRedisTemplate redis;

    RedisCooldownStore(StringRedisTemplate redis) {
        this.redis = Objects.requireNonNull(redis, "redis cannot be null");
    }

    @Override
    public boolean markIfAbsent(String key, Duration ttl) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        Boolean marked = redis.opsForValue().setIfAbsent(key, "1", ttl);
        if (marked == null) {
            throw new IllegalStateException("Redis returned null for SET NX on " + key
                    + " - possible connection interruption");
        }
        return marked;
    }

    @Override
    public void release(String key) {
        redis.delete(key);
    }
}
