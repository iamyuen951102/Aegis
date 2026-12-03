package com.aegis.infrastructure.outbox;

/**
 * Outbox 下游投递接口
 *
 * 当前仅有日志实现（无 MQ/事件总线）；接入 Kafka/RocketMQ 时新增实现即可，
 * 调度与重试逻辑不变。
 */
public interface OutboxPublisher {

    /**
     * 投递一条事件；失败应抛异常，由调度器记录重试
     */
    void publish(String decisionId, String payload);
}
