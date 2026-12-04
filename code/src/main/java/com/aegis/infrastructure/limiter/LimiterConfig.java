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
 * 接线点（尚未接入，见 TODO）：事前闸门在收到 precheck 时对"每日/每小时外呼次数"做一次校验，
 * 位置应在 `PrecheckService#precheck` 的规则判定**之前**（先拦频次、再跑 DRL，省一次规则执行），
 * 超限时返回 BLOCK（命中维度写进 hits 的可读原因）。当前只交付基础设施与单测。
 */
@Configuration
public class LimiterConfig {

    // TODO(Precheck 接入)：在 PrecheckService 判定前调用 FrequencyLimiter#check，
    // 把 exceededDimensions() 映射成 BLOCK 结论；需要与产品确认"超限算 BLOCK 还是 WARN"。
    @Bean
    @ConditionalOnBean(StringRedisTemplate.class)
    public FrequencyLimiter frequencyLimiter(
            StringRedisTemplate redis,
            @Value("${aegis.limiter.key-prefix:freq}") String keyPrefix,
            @Value("${aegis.limiter.ttl-grace-seconds:60}") long ttlGraceSeconds) {
        return new RedisFrequencyLimiter(new RedisCounterStore(redis, ttlGraceSeconds), keyPrefix);
    }
}
