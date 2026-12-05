package com.aegis.infrastructure.ledger;

/**
 * Outbox 记录状态
 *
 * NEW -> PROCESSING（被某实例领取，带租约）-> SENT / NEW（失败退避）/ FAILED
 * 租约过期的 PROCESSING 会被下一轮调度回收为 NEW，避免实例崩溃后记录永久卡住。
 */
public enum OutboxStatus {
    /** 待投递 */
    NEW,
    /** 已被某实例领取，租约期内其它实例不得重复投递 */
    PROCESSING,
    /** 已投递 */
    SENT,
    /** 超过最大重试次数，需人工介入 */
    FAILED
}
