package com.aegis.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 开启会话空闲回收与 Outbox 轮询所需的任务调度
 *
 * 与 {@link OutboxSchedulingConfig} 分开：即使运维关闭 Outbox 轮询，
 * 会话空闲回收（H-03）仍应继续生效。测试里用
 * {@code aegis.session.cleanup-enabled=false} 关掉，避免后台线程干扰断言。
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "aegis.session.cleanup-enabled", havingValue = "true", matchIfMissing = true)
public class SessionSchedulingConfig {
}
