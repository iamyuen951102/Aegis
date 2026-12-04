package com.aegis.infrastructure.limiter;

import java.time.Duration;

/**
 * 冷却标记存储（"同号码两次外呼之间的最小间隔"）
 *
 * 为什么不能复用 {@link CounterStore}：计数器按"窗口起点"分桶，窗口起点每次调用都在变，
 * 于是每次都是新键、每个键都是 1，永远不会超限。冷却语义是"上一次调用距今多久"，
 * 只能用带 TTL 的**占位键**（SET NX EX）表达。
 */
interface CooldownStore {

    /**
     * 占位：键不存在则写入并返回 true（=本次放行）；键已存在返回 false（=冷却中）
     *
     * 实现必须原子（Redis {@code SET key 1 NX EX ttl}），否则并发两次外呼会同时放行。
     */
    boolean markIfAbsent(String key, Duration ttl);
}
