package com.aegis.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 开启黑名单命令重试调度（M-03 返工）
 *
 * 测试置 {@code aegis.blacklist.retry-enabled=false}，避免后台线程干扰断言。
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "aegis.blacklist.retry-enabled", havingValue = "true", matchIfMissing = true)
public class BlacklistRetrySchedulingConfig {
}
