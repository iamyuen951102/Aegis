package com.aegis.domain.rule;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 规则集：规则集合 + ruleId 索引
 *
 * 注：技术方案中的 record + 可变字段写法不可编译（record 不允许实例字段），
 * 这里改为 final class，索引在构造时一次建好并冻结。
 */
public final class RuleSet {

    private final List<Rule> rules;
    private final Map<String, Rule> index;

    public RuleSet(List<Rule> rules) {
        if (rules == null || rules.isEmpty()) {
            throw new IllegalArgumentException("rule set cannot be empty");
        }
        Map<String, Rule> built = new LinkedHashMap<>();
        for (Rule rule : rules) {
            Rule previous = built.putIfAbsent(rule.id(), rule);
            if (previous != null) {
                throw new IllegalArgumentException("Duplicate rule id: " + rule.id());
            }
        }
        this.rules = List.copyOf(rules);
        // 用 LinkedHashMap + unmodifiableMap：Map.copyOf 不保证迭代顺序，
        // 而"规则顺序可复现"是决策可复现的前提
        this.index = Collections.unmodifiableMap(built);
    }

    /** 规则列表（保持规则包中的声明顺序，保证命中顺序可复现） */

    public List<Rule> rules() {
        return rules;
    }

    public Map<String, Rule> index() {
        return index;
    }

    public Optional<Rule> find(String ruleId) {
        return Optional.ofNullable(index.get(ruleId));
    }

    public int size() {
        return rules.size();
    }
}
