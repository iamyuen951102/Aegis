package com.aegis.infrastructure.cache;

/**
 * 缓存命中统计
 *
 * 两个口径分开暴露，避免自证：
 * - {@code l1HitRate}：真正的**缓存命中率** = l1Hits / (l1Hits + l1Misses)，验收指标看这个；
 * - {@code hitRate}：**服务率** = (l1Hits + l2Responses) / (l1Hits + l1Misses)，
 *   只要 Redis 正常它恒接近 1，不能用它证明缓存有效。
 *
 * @param l1Hits       Caffeine 命中次数（含命中 CLEAR 与 BLOCKED）
 * @param l1Misses     未命中 Caffeine 次数（必然落到 L2）
 * @param l2Responses  L2 给出明确结论的次数（BLOCKED/CLEAR，不含 UNKNOWN）
 * @param unknown      存储不可用/名单未加载的次数
 * @param blockedHits  判定为 BLOCKED 的次数（**含 L1 与 L2**，红线拦截量监控用）
 * @param l1HitRate    缓存命中率（验收口径）
 * @param hitRate      缓存服务率（含 L2）
 */
public record BlacklistStats(
        long l1Hits,
        long l1Misses,
        long l2Responses,
        long unknown,
        long blockedHits,
        double l1HitRate,
        double hitRate) {
}
