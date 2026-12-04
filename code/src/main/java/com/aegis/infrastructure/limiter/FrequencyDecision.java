package com.aegis.infrastructure.limiter;

import java.util.List;

/**
 * 多维度限流结论
 *
 * {@code allowed} 的语义：
 * - 任一维度超限 -> false（拒绝）
 * - 存储不可用的维度按"放行"处理并标记 {@code degraded}（见 {@link FrequencyLimiter} 的降级取舍）
 *
 * @param allowed   是否放行
 * @param degraded  是否发生过降级（放行但计数不可信，需要监控）
 * @param outcomes  各维度明细（顺序与入参规则一致）
 */
public record FrequencyDecision(boolean allowed, boolean degraded, List<RuleOutcome> outcomes) {

    public FrequencyDecision {
        outcomes = outcomes == null ? List.of() : List.copyOf(outcomes);
    }

    /** 被拒绝的维度名（便于日志/告警定位） */
    public List<String> exceededDimensions() {
        return outcomes.stream().filter(RuleOutcome::exceeded).map(RuleOutcome::dimension).toList();
    }
}
