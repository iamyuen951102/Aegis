package com.aegis.infrastructure.idempotency;

import java.time.Duration;
import java.util.Optional;

/**
 * 幂等记录存储（H-5）
 *
 * 语义是"同一请求只执行一次副作用"：
 * <ol>
 *   <li>{@link #claim} 原子占位（SET NX EX）。成功 = 我是第一个执行者；</li>
 *   <li>执行完成后 {@link #complete} 写入首次响应；</li>
 *   <li>后来的同键请求读到已完成响应则直接回放，读到占位中则 409。</li>
 * </ol>
 *
 * 实现必须保证 claim 原子（Redis {@code SET key value NX EX ttl}），
 * 否则并发两个同键请求都会执行。
 */
public interface IdempotencyStore {

    /** 占位：键不存在则写入并返回 true */
    boolean claim(String key, String value, Duration ttl);

    Optional<String> get(String key);

    /** 写入最终结果（覆盖占位值） */
    void complete(String key, String value, Duration ttl);

    /** 执行失败时释放占位，允许客户端重试 */
    void release(String key);
}
