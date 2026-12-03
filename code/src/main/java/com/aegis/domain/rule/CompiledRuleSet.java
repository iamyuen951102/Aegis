package com.aegis.domain.rule;

import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 已编译规则集：一次编译，多次求值
 *
 * 命中顺序 = 规则包声明顺序（不排序），保证同一输入多次判定结果一致。
 */
public final class CompiledRuleSet {

    private final RuleSet ruleSet;
    private final List<CompiledRule> rules;

    CompiledRuleSet(RuleSet ruleSet, List<CompiledRule> rules) {
        this.ruleSet = Objects.requireNonNull(ruleSet, "ruleSet cannot be null");
        this.rules = List.copyOf(rules);
    }

    public RuleSet ruleSet() {
        return ruleSet;
    }

    public List<CompiledRule> rules() {
        return rules;
    }

    public int size() {
        return rules.size();
    }

    /**
     * 全量求值（不短路），返回所有命中规则，用于决策留痕与事后审计
     */
    public List<RuleHit> evaluate(EvalContext context) {
        Objects.requireNonNull(context, "context cannot be null");
        List<RuleHit> hits = new ArrayList<>();
        for (CompiledRule compiled : rules) {
            boolean matched;
            try {
                matched = compiled.matches(context);
            } catch (RuntimeException e) {
                // 求值期异常（如规则字段类型与输入不符）必须带规则 ID，否则线上无法定位是哪条规则
                throw new IllegalArgumentException(
                        "Failed to evaluate rule " + compiled.rule().id() + ": " + e.getMessage(), e);
            }
            if (matched) {
                hits.add(compiled.toRuleHit());
            }
        }
        return List.copyOf(hits);
    }

    /** 是否存在 BLOCK 级命中，供事前闸门快速判定 */
    public boolean hasBlockingHit(EvalContext context) {
        return evaluate(context).stream()
                .anyMatch(hit -> hit.severity() == Severity.BLOCK);
    }
}
