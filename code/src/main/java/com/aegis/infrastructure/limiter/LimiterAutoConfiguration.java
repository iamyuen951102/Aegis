package com.aegis.infrastructure.limiter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;

/**
 * 频次限流**自动配置**
 *
 * 与 {@link com.aegis.infrastructure.cache.CacheAutoConfiguration} 同理：
 * `@ConditionalOnBean(StringRedisTemplate.class)` 必须放在自动配置里求值，
 * 放在普通 `@Configuration` 上会因求值顺序永远不匹配（探针实测过）。
 *
 * 接线点（尚未接入，见 TODO）：事前闸门在规则判定**之前**调用
 * {@code FrequencyLimiter#check}，把 {@code exceededDimensions()} 映射成 BLOCK/WARN
 * （待产品确认超限算 BLOCK 还是 WARN）。
 */
@AutoConfiguration
@AutoConfigureAfter(RedisAutoConfiguration.class)
@ConditionalOnBean(StringRedisTemplate.class)
public class LimiterAutoConfiguration {

    // TODO(Precheck 接入)：判定前调用 check，把 exceededDimensions() 映射成 BLOCK/WARN。
    @Bean
    public FrequencyLimiter frequencyLimiter(
            StringRedisTemplate redis,
            @Value("${aegis.limiter.key-prefix:freq}") String keyPrefix,
            @Value("${aegis.limiter.ttl-grace-seconds:60}") long ttlGraceSeconds) {
        return new RedisFrequencyLimiter(new RedisCounterStore(redis, ttlGraceSeconds), keyPrefix);
    }
}
