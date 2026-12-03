package com.aegis.agent.gate;

import com.aegis.domain.decision.DecisionResult;
import com.aegis.domain.decision.RuleHit;
import java.util.List;

/**
 * 事前闸门判定结果
 *
 * 与 {@link DecisionResult} 的区别：
 * - DecisionResult 是"策略结论"（Pass/Block/Warn/AllowDegraded），只有 Block/Warn 能携带命中
 * - GateDecision 把**全部命中**与**实际使用的规则版本**一并返回，保证 MEDIUM/LOW 命中也能留痕
 *
 * @param result      策略结论
 * @param hits        全部命中（按规则触发顺序）
 * @param ruleVersion 本次判定实际使用的规则版本（会话级固化证据）
 */
public record GateDecision(DecisionResult result, List<RuleHit> hits, String ruleVersion) {

    public GateDecision {
        if (result == null) {
            throw new IllegalArgumentException("result cannot be null");
        }
        hits = hits == null ? List.of() : List.copyOf(hits);
        if (ruleVersion == null || ruleVersion.isBlank()) {
            throw new IllegalArgumentException("ruleVersion cannot be blank");
        }
    }
}
