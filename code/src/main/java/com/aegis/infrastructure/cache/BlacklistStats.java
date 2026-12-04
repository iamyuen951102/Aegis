package com.aegis.infrastructure.cache;

/**
 * 缓存命中统计（口径见 {@link BlacklistCache}）
 *
 * @param l1Hits          Caffeine 命中次数
 * @param l2Responses     Redis 给出明确结论的次数（BLOCKED 或 CLEAR）
 * @param l1Misses        未命中 Caffeine 的次数（= l2Responses + unknown）
 * @param unknown         存储不可用、无法判定的次数
 * @param blockedHits     判定为 BLOCKED 的次数（含 L1/L2）
 * @param hitRate         (l1Hits + l2Responses) / (l1Hits + l1Misses)，0..1
 */
public record BlacklistStats(
        long l1Hits,
        long l2Responses,
        long l1Misses,
        long unknown,
        long blockedHits,
        double hitRate) {
}
