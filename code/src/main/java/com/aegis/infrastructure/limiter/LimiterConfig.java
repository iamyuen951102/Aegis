package com.aegis.infrastructure.limiter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 频次限流装配
 *
 * {@code @ConditionalOnBean(StringRedisTemplate.class)}：测试环境排除了 Redis 自动配置，
 * 此时不装配限流器（也不该装配）——限流是可选能力，缺 Redis 不能拖垮应用启动。
 *
 * 接线点：事前闸门在收到 precheck 时对"每日/每小时外呼次数"做一次校验（后续任务接入）；
 * 当前只交付基础设施与单测。
 */
@Configuration
public class LimiterConfig {

    @Bean
    @ConditionalOnBean(StringRedisTemplate.class)
    public FrequencyLimiter frequencyLimiter(
            StringRedisTemplate redis,
            @Value("${aegis.limiter.key-prefix:freq}") String keyPrefix,
            @Value("${aegis.limiter.ttl-grace-seconds:60}") long ttlGraceSeconds) {
        return new RedisFrequencyLimiter(new RedisCounterStore(redis, ttlGraceSeconds), keyPrefix);
    }
}
