package com.aegis.infrastructure.cache;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 黑名单缓存装配
 *
 * 与限流器一致：{@code @ConditionalOnBean(StringRedisTemplate.class)} —— 测试环境排除 Redis
 * 自动配置时不装配；生产缺 Redis 时由读路径返回 UNKNOWN，不会让应用启动失败。
 *
 * 配置沿用 {@code aegis.cache.blacklist.*}（application.yml 中已有 max-size / ttl-minutes），
 * 新增 {@code redis-ttl-minutes}（L2 过期时间）。
 *
 * 接线点（尚未接入）：事前闸门在 precheck 时用 `lookup` 取代调用方直传的 inBlacklist，
 * 把 BLOCKED/UNKNOWN 映射成 BLOCK/WARN。见 LimiterConfig 的同类 TODO。
 */
@Configuration
public class CacheConfig {

    @Bean
    @ConditionalOnBean(StringRedisTemplate.class)
    public BlacklistCache blacklistCache(
            StringRedisTemplate redis,
            @Value("${aegis.cache.blacklist.max-size:10000}") int maxSize,
            @Value("${aegis.cache.blacklist.ttl-minutes:5}") long l1TtlMinutes,
            @Value("${aegis.cache.blacklist.redis-ttl-minutes:60}") long redisTtlMinutes) {
        RedisBlacklistStore store = new RedisBlacklistStore(redis, Duration.ofMinutes(redisTtlMinutes).toSeconds());
        return new CaffeineRedisBlacklistCache(store, maxSize, Duration.ofMinutes(l1TtlMinutes));
    }
}
