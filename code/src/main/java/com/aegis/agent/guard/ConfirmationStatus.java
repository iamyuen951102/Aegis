package com.aegis.agent.guard;

/**
 * 二次确认在本次稽查中的实际状态（写入 {@link GuardDecision}，供审计与指标）
 */
public enum ConfirmationStatus {

    /** 无需确认（没有可被否决的中等严重度命中，或没有任何命中） */
    NOT_ATTEMPTED,

    /** 模型确认违规，告警照发 */
    CONFIRMED,

    /** 模型判定非违规，中等严重度告警被压制（命中仍留在 hits 中） */
    REJECTED,

    /** 本会话 LLM 预算已用尽，按采信规则处理 */
    BUDGET_EXHAUSTED,

    /** 调用超时，按采信规则处理（保守方向：宁可误报不可漏报） */
    TIMEOUT,

    /** 无可用确认能力（未配置/异常），按采信规则处理 */
    UNAVAILABLE
}
