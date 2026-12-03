package com.aegis.domain.rule;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.PatternSyntaxException;

import com.aegis.domain.decision.RuleHit;

/**
 * 规则引擎入口：规则集 -> 编译后规则集
 *
 * 典型用法：
 * <pre>{@code
 * RuleEngine engine = new RuleEngine();
 * CompiledRuleSet compiled = engine.compile(parsed.ruleSet());
 * List<RuleHit> hits = compiled.evaluate(ctx);
 * }</pre>
 */
public final class RuleEngine {

    private final ExpressionCompiler compiler;

    public RuleEngine() {
        this(new DefaultExpressionCompiler());
    }

    public RuleEngine(ExpressionCompiler compiler) {
        this.compiler = Objects.requireNonNull(compiler, "compiler cannot be null");
    }

    public CompiledRuleSet compile(RuleSet ruleSet) {
        Objects.requireNonNull(ruleSet, "ruleSet cannot be null");
        List<CompiledRule> compiled = new ArrayList<>(ruleSet.size());
        for (Rule rule : ruleSet.rules()) {
            try {
                compiled.add(new CompiledRule(rule, compiler.compile(rule.when())));
            } catch (PatternSyntaxException e) {
                // 非法正则在编译期就搞死，并带上规则 ID 与出错位置，便于规则运营定位
                throw new IllegalArgumentException(
                        "Rule " + rule.id() + " has an invalid regex: " + e.getDescription()
                                + " near index " + e.getIndex(), e);
            }
        }
        return new CompiledRuleSet(ruleSet, compiled);
    }

    /**
     * 便捷方法：编译并求值（每次调用都会重新编译，适合测试与一次性校验；
     * 请求链路上应复用 {@link #compile(RuleSet)} 的结果）
     */
    public List<RuleHit> evaluate(RuleSet ruleSet, EvalContext context) {
        return compile(ruleSet).evaluate(context);
    }
}
