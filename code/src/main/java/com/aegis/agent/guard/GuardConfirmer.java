package com.aegis.agent.guard;

/**
 * LLM 二次确认接口
 *
 * 契约：
 * 1. **只在规则已命中时被调用**，模型不负责发现违规，只判断"这次命中是不是误报"；
 * 2. **只能压制中等严重度告警**（见 {@link GuardAgent}），HIGH 不可被否决 ——
 *    漏掉一次威胁性表述的代价远高于一次多报；
 * 3. 任何不可用/异常/超时都必须明确返回 {@link Confirmation#UNAVAILABLE} 或抛异常由调用方降级，
 *    **不允许静默返回 REJECTED**（那等于用一次故障关掉合规检查）。
 */
public interface GuardConfirmer {

    /** 执行确认；实现方自行处理重试，超时由调用方控制 */
    Confirmation confirm(GuardConfirmationRequest request);

    /**
     * 是否具备确认能力
     *
     * 返回 false 时调用方不会发起请求、也不消耗本会话的 LLM 预算。
     */
    default boolean isAvailable() {
        return true;
    }
}
