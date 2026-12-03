package com.aegis.domain.rule;

import com.aegis.domain.decision.RuleHit;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * 编译后的规则：规则数据 + 已编译谓词
 */
public record CompiledRule(Rule rule, Predicate<EvalContext> predicate) {

    public CompiledRule {
        Objects.requireNonNull(rule, "rule cannot be null");
        Objects.requireNonNull(predicate, "predicate cannot be null");
    }

    public boolean matches(EvalContext context) {
        return predicate.test(context);
    }

    public RuleHit toRuleHit() {
        return toRuleHit(null);
    }

    /**
     * @param snippet 命中片段（如触发的原话），用于审计回溯
     */
    public RuleHit toRuleHit(String snippet) {
        return new RuleHit(
                rule.id(),
                rule.severity(),
                rule.message(),
                rule.legalBasis(),
                rule.actions(),
                snippet
        );
    }
}
