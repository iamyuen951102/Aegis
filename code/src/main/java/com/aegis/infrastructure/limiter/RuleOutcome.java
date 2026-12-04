package com.aegis.infrastructure.limiter;

/**
 * 单个维度的判定结果
 *
 * @param dimension 维度
 * @param limit     阈值
 * @param count     窗口内本次计数（含本次）
 * @param exceeded  是否超限
 * @param degraded  该维度是否因存储不可用而降级（降级时 count 无意义，且不阻断）
 */
public record RuleOutcome(String dimension, int limit, long count, boolean exceeded, boolean degraded) {
}
