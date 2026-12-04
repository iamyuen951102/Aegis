package com.aegis.infrastructure.cache;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * 黑名单 Redis 存储（集合 + "已加载"标记 + 临时集合原子切换）
 *
 * 键布局（同一租户三把键）：
 * <pre>
 * blacklist:&lt;tenant&gt;          Set  名单成员
 * blacklist:&lt;tenant&gt;:loaded   Str  已加载标记（TTL = 二级缓存时长）
 * blacklist:&lt;tenant&gt;:staging  Set  替换时的临时集合
 * </pre>
 *
 * 为什么需要 "loaded" 标记：集合本身有 TTL，过期后被 Redis 删除；若把"键不存在"当成
 * "不在名单里"，**名单过期就等于全员放行**（红线数据静默失效）。标记缺失时返回 UNKNOWN，
 * 迫使调用方按"不知道"处理，直到重新预加载。
 *
 * 为什么用临时集合 + RENAME：直接在正式键上 DEL 再 SADD，中途失败会留下"空名单/半份名单"，
 * 且读请求在中间态会看到 CLEAR。RENAME 对其它客户端是原子切换：要么读旧名单，要么读新名单。
 * 标记最后用 SET 写入，保证"标记存在 => 名单完整"。
 */
class RedisBlacklistStore implements BlacklistStore {

    /**
     * KEYS[1]=名单集合 KEYS[2]=loaded 标记 KEYS[3]=staging 集合，ARGV[1]=TTL 秒，ARGV[2..]=成员
     *
     * 固定返回 1；返回 null 代表脚本未真正执行（连接中断/集群切换），调用方必须按失败处理。
     */
    private static final RedisScript<Long> REPLACE_SCRIPT = new DefaultRedisScript<>("""
            local ttl = ARGV[1]
            redis.call('DEL', KEYS[3])
            for i = 2, #ARGV do
              redis.call('SADD', KEYS[3], ARGV[i])
            end
            if redis.call('EXISTS', KEYS[3]) == 1 then
              redis.call('RENAME', KEYS[3], KEYS[1])
            else
              redis.call('DEL', KEYS[1])
            end
            redis.call('SET', KEYS[2], '1', 'EX', ttl)
            return 1
            """, Long.class);

    /**
     * KEYS[1]=名单集合 KEYS[2]=loaded 标记，ARGV[1]=主体
     *
     * 返回：-1 未加载 / 0 不在名单 / 1 在名单
     */
    private static final RedisScript<Long> LOOKUP_SCRIPT = new DefaultRedisScript<>("""
            if redis.call('EXISTS', KEYS[2]) == 0 then
              return -1
            end
            if redis.call('SISMEMBER', KEYS[1], ARGV[1]) == 1 then
              return 1
            end
            return 0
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
    public BlacklistState lookup(String tenantId, String subjectId) {
        Long result = redis.execute(LOOKUP_SCRIPT, List.of(memberKey(tenantId), loadedKey(tenantId)), subjectId);
        if (result == null) {
            throw new IllegalStateException("Redis returned null for blacklist lookup on " + memberKey(tenantId)
                    + " - possible connection interruption or cluster failover");
        }
        return switch (result.intValue()) {
            case 1 -> BlacklistState.BLOCKED;
            case 0 -> BlacklistState.CLEAR;
            default -> BlacklistState.UNKNOWN;
        };
    }

    @Override
    public void replace(String tenantId, Collection<String> subjectIds) {
        Objects.requireNonNull(subjectIds, "subjectIds cannot be null");
        List<Object> args = new ArrayList<>(subjectIds.size() + 1);
        args.add(ttlSeconds);
        for (String subjectId : subjectIds) {
            args.add(Objects.requireNonNull(subjectId, "subjectId cannot be null"));
        }
        Long result = redis.execute(REPLACE_SCRIPT,
                List.of(memberKey(tenantId), loadedKey(tenantId), stagingKey(tenantId)), args.toArray());
        if (result == null) {
            // 不能静默当作成功：上层会据此清理 L1，未执行成功等于"名单没换、缓存却清了"
            throw new IllegalStateException("Redis returned null for blacklist replace on " + memberKey(tenantId));
        }
    }

    @Override
    public void add(String tenantId, Collection<String> subjectIds) {
        if (subjectIds.isEmpty()) {
            return;
        }
        redis.opsForSet().add(memberKey(tenantId), subjectIds.toArray(String[]::new));
        // 增量写入也要保证"已加载"标记存在，否则查询会因为标记缺失返回 UNKNOWN（fail-closed）
        redis.opsForValue().set(loadedKey(tenantId), "1", java.time.Duration.ofSeconds(ttlSeconds));
        redis.expire(memberKey(tenantId), java.time.Duration.ofSeconds(ttlSeconds));
    }

    @Override
    public void remove(String tenantId, Collection<String> subjectIds) {
        if (subjectIds.isEmpty()) {
            return;
        }
        redis.opsForSet().remove(memberKey(tenantId), subjectIds.toArray());
    }

    @Override
    public Collection<String> members(String tenantId) {
        java.util.Set<String> members = redis.opsForSet().members(memberKey(tenantId));
        return members == null ? java.util.Set.of() : members;
    }

    @Override
    public void delete(String tenantId) {
        redis.delete(List.of(memberKey(tenantId), loadedKey(tenantId), stagingKey(tenantId)));
    }

    private static String memberKey(String tenantId) {
        return "blacklist:" + escape(tenantId);
    }

    private static String loadedKey(String tenantId) {
        return memberKey(tenantId) + ":loaded";
    }

    private static String stagingKey(String tenantId) {
        return memberKey(tenantId) + ":staging";
    }

    /** 转义分隔符：冒号会拆错键结构，百分号是本转义符（先 % 后 :） */
    private static String escape(String value) {
        return value.replace("%", "%25").replace(":", "%3A");
    }
}
