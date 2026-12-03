package com.aegis.domain.rule;

/**
 * 规则包解析结果：元数据 + 可执行规则集
 */
public record ParsedRulePackage(RulePackageMeta meta, RuleSet ruleSet) {

    public ParsedRulePackage {
        if (meta == null) {
            throw new IllegalArgumentException("meta cannot be null");
        }
        if (ruleSet == null) {
            throw new IllegalArgumentException("ruleSet cannot be null");
        }
    }
}
