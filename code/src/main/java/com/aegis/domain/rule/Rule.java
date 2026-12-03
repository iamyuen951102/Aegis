package com.aegis.domain.rule;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.Severity;
import java.util.List;

/**
 * 合规规则（编译前的纯数据形态）
 *
 * @param id           规则ID（如 PC-001），规则包内唯一
 * @param name         规则名称
 * @param category     分类
 * @param severity     严重程度
 * @param when         触发条件表达式
 * @param message      命中提示语
 * @param legalBasis   法律/制度依据（可为 null）
 * @param actions      处置动作，至少一个
 * @param contextDeny  语境排除词（Guard Agent 降误报用，Day 4 生效）
 * @param suggestScript 推荐话术（SUGGEST_SCRIPT 动作使用）
 */
public record Rule(
        String id,
        String name,
        Category category,
        Severity severity,
        Expression when,
        String message,
        String legalBasis,
        List<Action> actions,
        List<String> contextDeny,
        String suggestScript
) {

    public Rule {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("rule id cannot be blank");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("rule name cannot be blank for " + id);
        }
        if (category == null) {
            throw new IllegalArgumentException("rule category cannot be null for " + id);
        }
        if (severity == null) {
            throw new IllegalArgumentException("rule severity cannot be null for " + id);
        }
        if (when == null) {
            throw new IllegalArgumentException("rule condition (when) cannot be null for " + id);
        }
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("rule message cannot be blank for " + id);
        }
        if (actions == null || actions.isEmpty()) {
            throw new IllegalArgumentException("rule actions cannot be empty for " + id);
        }
        actions = List.copyOf(actions);
        contextDeny = contextDeny == null ? List.of() : List.copyOf(contextDeny);
    }
}
