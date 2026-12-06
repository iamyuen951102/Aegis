package com.aegis.infrastructure.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 幂等能力自动配置（H-5）
 *
 * 与限流/缓存同理：`@ConditionalOnBean(StringRedisTemplate.class)` 必须放在自动配置里求值，
 * 放在普通 `@Configuration` 上会因求值顺序永远不匹配。
 *
 * 没有 Redis 时不注册任何 Bean：应用照常启动，只是不提供幂等保证（明确的可选能力，
 * 而不是"看起来有、实际不生效"）。
 */
@AutoConfiguration(after = RedisAutoConfiguration.class)
@ConditionalOnBean(StringRedisTemplate.class)
public class IdempotencyAutoConfiguration {

    @Bean
    public IdempotencyStore idempotencyStore(StringRedisTemplate redis) {
        return new RedisIdempotencyStore(redis);
    }

    @Bean
    public IdempotencyService idempotencyService(IdempotencyStore store, ObjectMapper objectMapper) {
        return new IdempotencyService(store, objectMapper);
    }

    /**
     * 过滤器顺序放在 Spring Security 之后（-100），
     * 这样键里的"调用方"来自已认证主体，而不是请求头自称的身份。
     */
    @Bean
    public FilterRegistrationBean<IdempotencyFilter> idempotencyFilter(IdempotencyService service) {
        FilterRegistrationBean<IdempotencyFilter> registration =
                new FilterRegistrationBean<>(new IdempotencyFilter(service));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 100);
        registration.addUrlPatterns("/api/v1/*");
        return registration;
    }
}
