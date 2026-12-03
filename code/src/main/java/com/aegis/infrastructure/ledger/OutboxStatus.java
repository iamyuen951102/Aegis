package com.aegis.infrastructure.ledger;

/**
 * Outbox 记录状态
 */
public enum OutboxStatus {
    /** 待投递 */
    NEW,
    /** 已投递 */
    SENT,
    /** 超过最大重试次数，需人工介入 */
    FAILED
}
