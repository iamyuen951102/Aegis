package com.aegis.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 开启 Outbox 轮询调度
 *
 * 测试环境置 {@code aegis.outbox.scheduling-enabled=false}，避免后台线程干扰断言。
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "aegis.outbox.scheduling-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxSchedulingConfig {
}
