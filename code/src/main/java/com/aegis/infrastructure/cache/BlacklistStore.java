package com.aegis.infrastructure.cache;

import java.util.Collection;

/**
 * 黑名单存储抽象（当前由 Redis 实现）
 *
 * 抽出接口的目的与频次限流一致：判定/缓存逻辑用内存替身穷举测试，
 * Redis 命令细节（SISMEMBER/SADD/EXPIRE 的原子性）单独测。
 */
interface BlacklistStore {

    /** 是否属于该租户黑名单 */
    boolean isMember(String tenantId, String subjectId);

    /** 替换该租户名单（原子：删旧 + 批量写 + 设 TTL） */
    void replace(String tenantId, Collection<String> subjectIds);

    /** 删除该租户名单 */
    void delete(String tenantId);
}
