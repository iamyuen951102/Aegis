package com.aegis.infrastructure.limiter;

/**
 * 单个维度的判定结果
 *
 * @param dimension 维度
 * @param limit     阈值
 * @param count     窗口内本次计数（含本次）；**降级时为 -1**，表示计数不可用（不是"0 次调用"）
 * @param exceeded  是否超限（降级维度恒为 false，即放行）
 * @param degraded  该维度是否因存储不可用而降级
 */
public record RuleOutcome(String dimension, int limit, long count, boolean exceeded, boolean degraded) {
}
