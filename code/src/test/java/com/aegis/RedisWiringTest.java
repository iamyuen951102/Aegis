package com.aegis;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.aegis.infrastructure.cache.BlacklistCache;
import com.aegis.infrastructure.limiter.FrequencyLimiter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 装配回归：Redis 自动配置生效时，Redis 支撑的两个 Bean 必须真的被创建
 *
 * 背景（真实踩过）：曾把 `@ConditionalOnBean(StringRedisTemplate.class)` 写在普通
 * `@Configuration` 上 —— 用户配置先于自动配置求值，条件恒为 false，**有 Redis 也不装配**，
 * 而测试环境排除了 Redis，所以两边都是"不装配"，缺陷被完全掩盖。
 * 本用例通过清空 `spring.autoconfigure.exclude` 打开 Redis 自动配置来钉死这个约定。
 *
 * 这里不需要真实 Redis 连接：`StringRedisTemplate`/连接工厂是懒连接，测试只验Bean 存在。
 */
@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=",
        "management.health.redis.enabled=false"
})
class RedisWiringTest {

    @Autowired(required = false)
    private BlacklistCache blacklistCache;

    @Autowired(required = false)
    private FrequencyLimiter frequencyLimiter;

    @Test
    void redisBackedBeansAreRegisteredWhenRedisAutoConfigurationIsEnabled() {
        assertNotNull(blacklistCache,
                "BlacklistCache 未装配：检查 CacheAutoConfiguration 是否在 AutoConfiguration.imports 中");
        assertNotNull(frequencyLimiter,
                "FrequencyLimiter 未装配：检查 LimiterAutoConfiguration 是否在 AutoConfiguration.imports 中");
    }
}
