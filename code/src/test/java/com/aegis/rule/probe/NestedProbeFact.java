package com.aegis.rule.probe;

import com.aegis.rule.RuleExecutionService;
import com.aegis.rule.fact.PrecheckFact;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 测试专用 Fact：在被 Drools 调用 accessor 时触发一次嵌套 evaluate，
 * 用于验证 RuleExecutionService 的命中收集作用域可嵌套（曾丢外层命中）。
 */
public record NestedProbeFact(boolean trigger) {

    /** 由测试注入：嵌套调用的目标服务 */
    public static RuleExecutionService nestedTarget;

    private static final AtomicBoolean ENTERED = new AtomicBoolean();

    public static void reset() {
        ENTERED.set(false);
    }

    @Override
    public boolean trigger() {
        if (trigger && ENTERED.compareAndSet(false, true)) {
            nestedTarget.evaluate(new PrecheckFact("t-nested", "c-nested", "a", 22, 0, false));
        }
        return trigger;
    }
}
