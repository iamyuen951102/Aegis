package com.aegis.agent.guard;

/**
 * LLM 二次确认的结论
 *
 * {@code UNAVAILABLE} 表示"没有可用的确认能力"（未配置 LLM、调用异常），
 * 与 {@code REJECTED}（模型明确判定非违规）语义不同：前者必须采信规则。
 */
public enum Confirmation {

    /** 模型确认违规 */
    CONFIRMED,

    /** 模型判定非违规（可压制中等严重度告警） */
    REJECTED,

    /** 不可用（未配置/异常），按采信规则处理 */
    UNAVAILABLE
}
