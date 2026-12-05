package com.aegis.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 开启质检任务租约回收调度（P1-7）
 *
 * 测试置 {@code aegis.agent.audit.lease-check-enabled=false}，避免后台线程干扰断言。
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "aegis.agent.audit.lease-check-enabled",
        havingValue = "true", matchIfMissing = true)
public class AuditSchedulingConfig {
}
