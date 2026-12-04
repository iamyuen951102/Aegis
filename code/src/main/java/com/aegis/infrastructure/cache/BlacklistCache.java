package com.aegis.infrastructure.cache;

import java.util.Collection;

/**
 * 黑名单二级缓存
 *
 * 查询路径：
 * <pre>
 * lookup(tenant, subject)
 *   1. L1 Caffeine（5 分钟）      -> 命中直接返回（含 CLEAR，负缓存即穿透保护）
 *   2. L2 Redis 集合成员判断（1 小时 TTL）
 *        - 成员        -> BLOCKED，回填 L1
 *        - 非成员      -> CLEAR，回填 L1（负缓存）
 *        - 异常/超时   -> UNKNOWN（不缓存，避免故障被"固化" 5 分钟）
 * </pre>
 *
 * 两个刻意取舍：
 * 1. **不把 CLEAR 写进 Redis**：`SISMEMBER` 本身就是 O(1)，写 miss 标记只会让 Redis 承担
 *    "每个陌生号码一条键"的穿透压力；穿透保护放在 L1 负担最轻。
 * 2. **UNKNOWN 不缓存**：Redis 抖动但秒级恢复时，不应该让一次故障影响后续 5 分钟的判断。
 */
public interface BlacklistCache {

    /**
     * 查询黑名单状态（永不抛存储异常：不可用时返回 {@link BlacklistState#UNKNOWN}）
     */
    BlacklistState lookup(String tenantId, String subjectId);

    /**
     * 批量预加载：**替换**该租户的黑名单集合（先删后写，避免残留已移出名单的号码）
     *
     * 同时清理该租户的 L1 负缓存，防止刚加入黑名单的号码在 5 分钟内仍被判 CLEAR。
     *
     * @param subjectIds 黑名单主体（为空表示清空该租户名单）
     */
    void preload(String tenantId, Collection<String> subjectIds);

    /** 失效该租户的一级缓存与二级集合（名单整体撤销/误加载时使用） */
    void invalidate(String tenantId);

    /** 命中统计（用于验收"命中率 > 95%"） */
    BlacklistStats stats();
}
