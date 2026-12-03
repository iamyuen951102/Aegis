package com.aegis.infrastructure.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 默认投递实现：仅写日志（P3 无 MQ）
 *
 * 作用是把 Outbox 链路真正跑起来（状态流转 + 重试 + 监控位），
 * 而不是留一个"永远 NEW"的表。
 */
@Component
@ConditionalOnProperty(name = "aegis.outbox.publisher", havingValue = "logging", matchIfMissing = true)
public class LoggingOutboxPublisher implements OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(LoggingOutboxPublisher.class);

    @Override
    public void publish(String decisionId, String payload) {
        log.info("[outbox] decision published decisionId={} bytes={}", decisionId, payload.length());
    }
}
