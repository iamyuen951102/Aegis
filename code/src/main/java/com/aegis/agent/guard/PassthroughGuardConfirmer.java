package com.aegis.agent.guard;

/**
 * 默认二次确认实现：**不确认**
 *
 * 当前 LLM 尚未接入（{@code aegis.llm.api-key} 为空即未配置），因此默认不消耗预算、
 * 不发起任何网络调用，全部命中按规则判定采信（保守方向）。
 *
 * 接入真实模型时新增一个 {@link GuardConfirmer} 实现并在 {@link GuardConfig} 中替换本类即可，
 * GuardAgent 无需改动。
 */
public class PassthroughGuardConfirmer implements GuardConfirmer {

    @Override
    public Confirmation confirm(GuardConfirmationRequest request) {
        return Confirmation.UNAVAILABLE;
    }

    @Override
    public boolean isAvailable() {
        return false;
    }
}
