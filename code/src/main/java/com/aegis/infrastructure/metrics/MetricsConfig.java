package com.aegis.infrastructure.metrics;

import com.aegis.infrastructure.cache.BlacklistCache;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 指标装配
 *
 * 只做一件事：把黑名单缓存的命中率绑成 Gauge（指标是旁路，拿不到缓存就不绑）。
 *
 * 限流器当前没有统计接口，故未暴露指标 —— 已在实施日志遗留中记录，
 * 不为了"看起来指标齐全"编造一个没人更新、永远为 0 的计数器。
 */
@Configuration
public class MetricsConfig {

    @Bean
    public AegisMetrics aegisMetrics(
            io.micrometer.core.instrument.MeterRegistry registry,
            ObjectProvider<BlacklistCache> blacklistCache) {
        AegisMetrics metrics = new AegisMetrics(registry);
        BlacklistCache cache = blacklistCache.getIfAvailable();
        if (cache != null) {
            metrics.bindBlacklist("default", cache::stats);
        }
        return metrics;
    }
}
