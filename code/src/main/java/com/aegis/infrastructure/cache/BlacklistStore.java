package com.aegis.infrastructure.cache;

import java.util.Collection;

/**
 * 黑名单存储抽象（当前由 Redis 实现）
 *
 * 抽出接口的目的与频次限流一致：判定/缓存逻辑用内存替身穷举测试，
 * Redis 命令细节（Lua 原子切换、过期与"已加载"标记）单独测。
 */
interface BlacklistStore {

    /**
     * 查询黑名单状态
     *
     * 必须是**三态**：名单未加载（进程刚起/名单过期未刷新）不能被当成"不在名单里"，
     * 否则红线数据会静默失效（见 {@link CaffeineRedisBlacklistCache} 的类注释）。
     */
    BlacklistState lookup(String tenantId, String subjectId);

    /**
     * 替换该租户名单（Lua 内：建临时集合 -> RENAME 原子切换 -> 写"已加载"标记）
     *
     * @param subjectIds 空集合表示"已加载且名单为空"（全员 CLEAR，而不是 UNKNOWN）
     */
    void replace(String tenantId, Collection<String> subjectIds);

    /** 增量加入（集合不存在时创建，并确保 loaded 标记与 TTL 存在） */
    void add(String tenantId, Collection<String> subjectIds);

    /** 增量移除 */
    void remove(String tenantId, Collection<String> subjectIds);

    /** 当前成员（未加载返回空集合） */
    Collection<String> members(String tenantId);

    /** 删除该租户名单（名单整体撤销后回到 UNKNOWN，直到下次预加载） */
    void delete(String tenantId);
}
