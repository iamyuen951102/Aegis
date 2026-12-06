package com.aegis.infrastructure.limiter;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Redis 冷却标记（SET NX EX + 比较删除）
 *
 * 键：{@code cooldown:<tenant>:<subject>}，值 = 预约 token，TTL = 最小呼叫间隔。
 * 返回 null（连接中断/集群切换）视为失败，由上层按 fail-closed 处理。
 *
 * 为什么释放要用 Lua：GET 与 DEL 两条命令之间可能被另一路并发改写，
 * "比较通过后删掉的其实是别人刚写的占位"就会误放行。Lua 脚本在 Redis 内原子执行。
 */
class RedisCooldownStore implements CooldownStore {

    /**
     * 仅当值等于 ARGV[1] 时删除：返回 1 = 已删除，0 = 不存在或值不同
     */
    private static final RedisScript<Long> RELEASE_IF_MATCH = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;

    RedisCooldownStore(StringRedisTemplate redis) {
        this.redis = Objects.requireNonNull(redis, "redis cannot be null");
    }

    @Override
    public boolean reserveIfAbsent(String key, String token, Duration ttl) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("token cannot be blank");
        }
        Boolean marked = redis.opsForValue().setIfAbsent(key, token, ttl);
        if (marked == null) {
            throw new IllegalStateException("Redis returned null for SET NX on " + key
                    + " - possible connection interruption");
        }
        return marked;
    }

    @Override
    public boolean releaseIfTokenMatches(String key, String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        Long deleted = redis.execute(RELEASE_IF_MATCH, List.of(key), token);
        if (deleted == null) {
            throw new IllegalStateException("Redis returned null for compare-and-delete on " + key
                    + " - possible connection interruption");
        }
        return deleted > 0L;
    }

    @Override
    public void release(String key) {
        redis.delete(key);
    }

    @Override
    public boolean exists(String key) {
        Boolean present = redis.hasKey(key);
        if (present == null) {
            throw new IllegalStateException("Redis returned null for EXISTS on " + key
                    + " - possible connection interruption");
        }
        return present;
    }
}
