package com.aegis.infrastructure.ledger;

/**
 * 留痕上下文（调用方提供，与规则无关）
 *
 * @param tenantId    租户
 * @param subjectType 主体类型：CASE / SESSION / AGENT
 * @param subjectId   主体 ID
 * @param stage       阶段：PRECHECK / GUARD / AUDIT
 * @param snapshot    脱敏后的输入对象（会被序列化并计算哈希）
 * @param costMs      **规则判定耗时**（毫秒，不含本次留痕落库；落库自身耗时无法写进自己的行，
 *                     API 侧总延迟请看 Micrometer HTTP 指标）
 */
public record LedgerContext(
        String tenantId,
        String subjectType,
        String subjectId,
        String stage,
        Object snapshot,
        long costMs
) {
}
