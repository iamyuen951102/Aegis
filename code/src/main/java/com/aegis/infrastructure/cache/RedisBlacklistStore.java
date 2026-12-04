package com.aegis.infrastructure.cache;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * 黑名单 Redis 存储（Set 结构）
 *
 * 键：{@code blacklist:<tenant>}，成员：主体 ID。TTL = 配置的二级缓存时长（默认 1 小时）。
 *
 * 为什么"替换"用 Lua：DEL + SADD + EXPIRE 分三次发，中间失败会留下
 * ①删了旧名单但没写新名单（空窗期放行）或 ②写了新名单但没 TTL（永不过期）两种坏状态。
 * Lua 内一次做完，失败即整体失败，由上层返回 UNKNOWN。
 */
class RedisBlacklistStore implements BlacklistStore {

    /** KEYS[1]=名单键，ARGV[1]=TTL 秒，ARGV[2..]=成员 */
    private static final RedisScript<Long> REPLACE_SCRIPT = new DefaultRedisScript<>("""
            redis.call('DEL', KEYS[1])
            if #ARGV > 1 then
              for i = 2, #ARGV do
                redis.call('SADD', KEYS[1], ARGV[i])
              end
              redis.call('EXPIRE', KEYS[1], ARGV[1])
            end
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final long ttlSeconds;

    RedisBlacklistStore(StringRedisTemplate redis, long ttlSeconds) {
        this.redis = Objects.requireNonNull(redis, "redis cannot be null");
        if (ttlSeconds <= 0) {
            throw new IllegalArgumentException("ttlSeconds must be positive");
        }
        this.ttlSeconds = ttlSeconds;
    }

    @Override
    public boolean isMember(String tenantId, String subjectId) {
        Boolean member = redis.opsForSet().isMember(key(tenantId), subjectId);
        if (member == null) {
            throw new IllegalStateException("Redis returned null for SISMEMBER on " + key(tenantId));
        }
        return member;
    }

    @Override
    public void replace(String tenantId, Collection<String> subjectIds) {
        Objects.requireNonNull(subjectIds, "subjectIds cannot be null");
        List<Object> args = new ArrayList<>(subjectIds.size() + 1);
        args.add(ttlSeconds);
        for (String subjectId : subjectIds) {
            args.add(Objects.requireNonNull(subjectId, "subjectId cannot be null"));
        }
        redis.execute(REPLACE_SCRIPT, List.of(key(tenantId)), args.toArray());
    }

    @Override
    public void delete(String tenantId) {
        redis.delete(key(tenantId));
    }

    private static String key(String tenantId) {
        return "blacklist:" + tenantId.replace("%", "%25").replace(":", "%3A");
    }
}
