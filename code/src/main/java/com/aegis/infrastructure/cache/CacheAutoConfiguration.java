package com.aegis.infrastructure.cache;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;

/**
 * 黑名单缓存**自动配置**
 *
 * 为什么必须是自动配置而不是普通 {@code @Configuration}：
 * {@code @ConditionalOnBean} 只检查"已注册的 BeanDefinition"。用户配置类在
 * {@code AutoConfigurationImportSelector}（DeferredImportSelector）之前解析，
 * 此时 Redis 自动配置还没注册 {@code StringRedisTemplate} —— 条件恒为 false，
 * **有 Redis 也不会装配**（已用探针实测：redisTemplates=1 而本配置的 bean=0）。
 * 放进 `META-INF/spring/...AutoConfiguration.imports` 后，求值顺序才正确。
 *
 * 接线点（尚未接入）：事前闸门用 `lookup` 取代调用方直传的 inBlacklist；
 * BLOCKED -> BLOCK，UNKNOWN 的处置需产品确认（建议 BLOCK 或强制转人工）。
 */
@AutoConfiguration
@AutoConfigureAfter(RedisAutoConfiguration.class)
@ConditionalOnBean(StringRedisTemplate.class)
public class CacheAutoConfiguration {

    @Bean
    public BlacklistCache blacklistCache(
            StringRedisTemplate redis,
            @Value("${aegis.cache.blacklist.max-size:10000}") int maxSize,
            @Value("${aegis.cache.blacklist.ttl-minutes:5}") long l1TtlMinutes,
            @Value("${aegis.cache.blacklist.clear-ttl-seconds:60}") long clearTtlSeconds,
            @Value("${aegis.cache.blacklist.redis-ttl-minutes:60}") long redisTtlMinutes) {
        if (redisTtlMinutes < 1) {
            throw new IllegalArgumentException(
                    "aegis.cache.blacklist.redis-ttl-minutes must be >= 1 (the loaded marker expires with it)");
        }
        if (clearTtlSeconds < 1 || clearTtlSeconds > Duration.ofMinutes(l1TtlMinutes).toSeconds()) {
            throw new IllegalArgumentException(
                    "aegis.cache.blacklist.clear-ttl-seconds must be within 1.." + Duration.ofMinutes(l1TtlMinutes).toSeconds());
        }
        RedisBlacklistStore store = new RedisBlacklistStore(redis, Duration.ofMinutes(redisTtlMinutes).toSeconds());
        return new CaffeineRedisBlacklistCache(store, maxSize,
                Duration.ofMinutes(l1TtlMinutes), Duration.ofSeconds(clearTtlSeconds));
    }
}
