package com.aegis.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.domain.decision.RuleHit;
import com.aegis.rule.fact.PrecheckFact;
import com.aegis.rule.probe.BoomProbeFact;
import com.aegis.rule.probe.NestedProbeFact;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kie.api.KieBase;

/**
 * 服务层行为回归：嵌套求值不丢命中、异常后不污染下一次调用
 *
 * 背景：早期实现用“内层覆盖 ThreadLocal 后直接 remove()”，嵌套时外层命中被静默吞掉；
 * 这里用真实 Drools 规则触发嵌套/异常，防止该类缺陷回归。
 */
class RuleExecutionServiceNestingTest {

    private static final String DRL = """
            package aegis.rules.probe;

            import com.aegis.rule.probe.NestedProbeFact;
            import com.aegis.rule.probe.BoomProbeFact;

            rule "PROBE-OUTER"
              @ruleId("PROBE-OUTER")
              @severity("LOW")
              @message("outer")
              @legalBasis("内部测试依据")
              @actions("AUDIT_ONLY")
            when
              $f: NestedProbeFact(trigger == true)
            then
            end

            rule "PROBE-BOOM"
              @ruleId("PROBE-BOOM")
              @severity("HIGH")
              @message("boom")
              @legalBasis("内部测试依据")
              @actions("ALERT")
            when
              $f: BoomProbeFact(boom == true)
            then
            end

            rule "PROBE-PC001"
              @ruleId("PROBE-PC001")
              @severity("BLOCK")
              @message("hour out of window")
              @legalBasis("内部测试依据")
              @actions("BLOCK")
            when
              $f: com.aegis.rule.fact.PrecheckFact(localHour > 21)
            then
            end
            """;

    private RuleExecutionService service;

    @BeforeEach
    void setUp() {
        Map<String, String> drls = new LinkedHashMap<>();
        drls.put("probe.drl", DRL);
        KieBase kieBase = DrlRuleBaseFactory.fromDrlTexts(drls);
        new RuleMetadataResolver().validateAll(kieBase);
        service = new RuleExecutionService(kieBase, new RuleMetadataResolver());
        NestedProbeFact.nestedTarget = service;
        NestedProbeFact.reset();
    }

    @Test
    void nestedEvaluateDoesNotSwallowOuterHits() {
        List<String> outerIds = ids(service.evaluate(new NestedProbeFact(true)));

        // 外层规则必须命中；内层的 PROBE-PC001 不应串进外层结果
        assertEquals(List.of("PROBE-OUTER"), outerIds);
    }

    @Test
    void nestedEvaluateResultIsIsolatedFromOuter() {
        List<RuleHit> outer = service.evaluate(new NestedProbeFact(true));

        assertTrue(outer.stream().noneMatch(hit -> hit.ruleId().equals("PROBE-PC001")));
        assertEquals(1, outer.size());
    }

    @Test
    void exceptionDuringExecutionDoesNotPolluteFollowingCalls() {
        assertThrows(RuntimeException.class, () -> service.evaluate(new BoomProbeFact(true)));

        // 作用域必须已恢复/清理：下一次调用结果正常且不残留 PROBE-BOOM
        List<String> nextIds = ids(service.evaluate(new PrecheckFact("t", "c", "a", 22, 0)));
        assertEquals(List.of("PROBE-PC001"), nextIds);
    }

    @Test
    void repeatedCallsAfterFailureStayConsistent() {
        for (int i = 0; i < 3; i++) {
            assertThrows(RuntimeException.class, () -> service.evaluate(new BoomProbeFact(true)));
            assertEquals(List.of("PROBE-PC001"),
                    ids(service.evaluate(new PrecheckFact("t", "c", "a", 22, 0))));
        }
    }

    private static List<String> ids(List<RuleHit> hits) {
        return hits.stream().map(RuleHit::ruleId).toList();
    }
}
