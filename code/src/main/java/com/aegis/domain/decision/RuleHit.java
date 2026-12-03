package com.aegis.domain.decision;

import java.util.List;

/**
 * 规则命中记录
 *
 * @param ruleId 规则ID
 * @param severity 严重程度
 * @param message 消息
 * @param legalBasis 法律依据
 * @param actions 处置动作列表
 * @param snippet 命中片段（用于审计回溯）
 */
public record RuleHit(
    String ruleId,
    Severity severity,
    String message,
    String legalBasis,
    List<Action> actions,
    String snippet
) {
    public RuleHit {
        if (ruleId == null || ruleId.isBlank()) {
            throw new IllegalArgumentException("RuleId cannot be blank");
        }
        if (severity == null) {
            throw new IllegalArgumentException("Severity cannot be null");
        }
        if (actions == null || actions.isEmpty()) {
            throw new IllegalArgumentException("Actions cannot be empty");
        }
        // 防御性拷贝：record 只保证引用不可变，不拷贝则调用方可篡改"已做出"的判定
        actions = List.copyOf(actions);
    }
}
