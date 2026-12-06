package com.aegis.infrastructure.idempotency;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Redis 幂等记录（SET NX EX）
 *
 * 值有两种形态：占位标记（执行中）与序列化后的首次响应（已完成）。
 * 返回 null（连接中断/集群切换）视为失败，由上层按 fail-closed 处理（B-7）。
 */
class RedisIdempotencyStore implements IdempotencyStore {

    private final StringRedisTemplate redis;

    RedisIdempotencyStore(StringRedisTemplate redis) {
        this.redis = Objects.requireNonNull(redis, "redis cannot be null");
    }

    @Override
    public boolean claim(String key, String value, Duration ttl) {
        Boolean claimed = redis.opsForValue().setIfAbsent(key, value, ttl);
        if (claimed == null) {
            throw new IllegalStateException("Redis returned null for SET NX on " + key
                    + " - possible connection interruption");
        }
        return claimed;
    }

    @Override
    public Optional<String> get(String key) {
        return Optional.ofNullable(redis.opsForValue().get(key));
    }

    @Override
    public void complete(String key, String value, Duration ttl) {
        redis.opsForValue().set(key, value, ttl);
    }

    @Override
    public void release(String key) {
        redis.delete(key);
    }
}
