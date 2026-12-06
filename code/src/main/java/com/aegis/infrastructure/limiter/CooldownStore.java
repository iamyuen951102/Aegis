package com.aegis.infrastructure.limiter;

import java.time.Duration;

/**
 * 冷却标记存储（"同号码两次外呼之间的最小间隔"）
 *
 * 为什么不能复用 {@link CounterStore}：计数器按"窗口起点"分桶，窗口起点每次调用都在变，
 * 于是每次都是新键、每个键都是 1，永远不会超限。冷却语义是"上一次调用距今多久"，
 * 只能用带 TTL 的**占位键**（SET NX EX）表达。
 *
 * 所有权（F-3）：占位值不再是固定的 "1"，而是每次预约生成的 token。
 * 释放必须"值匹配才删除"，否则任何知道 tenant+phone 的调用方都能解除别人的冷却。
 */
interface CooldownStore {

    /**
     * 占位：键不存在则写入 token 并返回 true（=本次放行）；键已存在返回 false（=冷却中）
     *
     * 实现必须原子（Redis {@code SET key token NX EX ttl}），否则并发两次外呼会同时放行。
     */
    boolean reserveIfAbsent(String key, String token, Duration ttl);

    /**
     * 按 token 释放：仅当键的当前值与 token 相同时删除。
     *
     * 必须是原子的"比较并删除"（Redis Lua：GET==ARGV 则 DEL），
     * 否则并发下可能出现"比较通过后、删除前被另一路改写"的竞态。
     *
     * @return true = 已删除；false = 键不存在或 token 不匹配（都表示"你没删到别人的占位"）
     */
    boolean releaseIfTokenMatches(String key, String token);

    /**
     * 无条件删除（管理员强制释放）。语义明确：绕过所有权，仅由受权入口调用。
     */
    void release(String key);

    /**
     * 占位是否还在。仅用于把"已过期"（幂等成功）与"token 不匹配"（403）区分开。
     */
    boolean exists(String key);

    /**
     * 兼容旧实现/旧测试：不区分所有权的占位（值固定 "1"）
     *
     * @deprecated 新代码请用 {@link #reserveIfAbsent(String, String, Duration)} 以携带 token
     */
    @Deprecated
    default boolean markIfAbsent(String key, Duration ttl) {
        return reserveIfAbsent(key, "1", ttl);
    }
}
