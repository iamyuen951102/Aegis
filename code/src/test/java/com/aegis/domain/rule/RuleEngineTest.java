package com.aegis.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import com.aegis.domain.rule.yaml.YamlRuleParser;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class RuleEngineTest {

    private static ParsedRulePackage rulePackage;
    private static CompiledRuleSet compiled;

    @BeforeAll
    static void loadRules() {
        rulePackage = new YamlRuleParser().parseClasspath("rules/collection-compliance-v2.3.0.yml");
        compiled = new RuleEngine().compile(rulePackage.ruleSet());
    }

    @Test
    void compilesEveryRuleInPackage() {
        assertEquals(rulePackage.ruleSet().size(), compiled.size());
    }

    @Test
    void pc001BlocksOutsideAllowedCallWindow() {
        List<RuleHit> hits = compiled.evaluate(MapEvalContext.builder()
                .set("callTime.localHour", 22)
                .build());

        assertEquals(1, hits.size());
        assertEquals("PC-001", hits.get(0).ruleId());
        assertEquals(Severity.BLOCK, hits.get(0).severity());
        assertTrue(compiled.hasBlockingHit(MapEvalContext.builder()
                .set("callTime.localHour", 22).build()));
    }

    @Test
    void pc001PassesInsideAllowedCallWindow() {
        List<RuleHit> hits = compiled.evaluate(MapEvalContext.builder()
                .set("callTime.localHour", 12)
                .build());

        assertTrue(hits.isEmpty());
        assertFalse(compiled.hasBlockingHit(MapEvalContext.builder()
                .set("callTime.localHour", 12).build()));
    }

    @Test
    void pc002AndPc003BlockWhenThresholdReached() {
        List<RuleHit> hits = compiled.evaluate(MapEvalContext.builder()
                .set("todayCallCount", 3)
                .set("inBlacklist", true)
                .build());

        List<String> ids = hits.stream().map(RuleHit::ruleId).toList();
        assertEquals(List.of("PC-002", "PC-003"), ids);
    }

    @Test
    void rt002RequiresBothAuthorityWordAndSelfAssertion() {
        List<RuleHit> impersonating = compiled.evaluate(MapEvalContext.builder()
                .set("window.text", "我是公安局的，你现在必须还钱")
                .build());
        assertTrue(impersonating.stream().anyMatch(hit -> hit.ruleId().equals("RT-002")));

        List<RuleHit> innocent = compiled.evaluate(MapEvalContext.builder()
                .set("window.text", "我是XX公司的客服")
                .build());
        assertFalse(innocent.stream().anyMatch(hit -> hit.ruleId().equals("RT-002")));
    }

    @Test
    void rt003DetectsAuthorityOverreachWithSuggestedScript() {
        List<RuleHit> hits = compiled.evaluate(MapEvalContext.builder()
                .set("window.text", "我可以给你减免这部分")
                .build());

        RuleHit hit = hits.stream()
                .filter(h -> h.ruleId().equals("RT-003"))
                .findFirst()
                .orElseThrow();
        assertEquals(Severity.MEDIUM, hit.severity());
        assertTrue(rulePackage.ruleSet().find("RT-003").orElseThrow()
                .suggestScript().contains("书面申请"));
    }

    @Test
    void qa003FlagsSuspiciouslyShortCompletedCall() {
        List<RuleHit> hits = compiled.evaluate(MapEvalContext.builder()
                .set("duration", 20)
                .set("status", "COMPLETED")
                .build());

        assertTrue(hits.stream().anyMatch(hit -> hit.ruleId().equals("QA-003")));
    }

    @Test
    void qa003IgnoresActiveSessionEvenIfShort() {
        List<RuleHit> hits = compiled.evaluate(MapEvalContext.builder()
                .set("duration", 20)
                .set("status", "ACTIVE")
                .build());

        assertFalse(hits.stream().anyMatch(hit -> hit.ruleId().equals("QA-003")));
    }

    @Test
    void emptyContextMatchesNoRule() {
        assertTrue(compiled.evaluate(MapEvalContext.builder().build()).isEmpty());
    }

    @Test
    void hitOrderFollowsPackageDeclarationOrder() {
        List<RuleHit> hits = compiled.evaluate(MapEvalContext.builder()
                .set("todayCallCount", 5)
                .set("inBlacklist", true)
                .set("window.text", "我是法院的，不还就抓你")
                .build());

        List<String> ids = hits.stream().map(RuleHit::ruleId).toList();
        List<String> sortedByDeclaration = ids.stream()
                .sorted((a, b) -> Integer.compare(
                        indexOf(a), indexOf(b)))
                .toList();
        assertEquals(sortedByDeclaration, ids);
    }

    @Test
    void invalidRegexFailsAtCompileWithRuleId() {
        Rule rule = new Rule("SM-REGEX", "坏正则", Category.PROHIBITED_PHRASE, Severity.MEDIUM,
                new FieldExpr("window.text", Operator.MATCHES, "([a-z"),
                "msg", null, List.of(Action.ALERT), null, null);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new RuleEngine().compile(new RuleSet(List.of(rule))));

        assertTrue(e.getMessage().contains("SM-REGEX"));
        assertTrue(e.getMessage().toLowerCase().contains("regex"));
    }

    @Test
    void evaluationTypeErrorCarriesRuleId() {
        Rule rule = new Rule("SM-TYPE", "类型错配", Category.PROCESS, Severity.LOW,
                new FieldExpr("duration", Operator.CONTAINS_ANY, List.of("30")),
                "msg", null, List.of(Action.AUDIT_ONLY), null, null);
        CompiledRuleSet single = new RuleEngine().compile(new RuleSet(List.of(rule)));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> single.evaluate(MapEvalContext.builder().set("duration", 30).build()));

        assertTrue(e.getMessage().contains("SM-TYPE"));
    }

    @Test
    void compiledRuleSetIsSafeForConcurrentEvaluation() throws Exception {
        // 虚拟线程并发共享同一编译结果：命中结果必须与单线程一致
        List<Integer> hours = List.of(7, 8, 12, 21, 22);
        List<Integer> expected = List.of(1, 0, 0, 0, 1);
        List<Integer> actual = new java.util.ArrayList<>();

        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            List<java.util.concurrent.Future<Integer>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < 240; i++) {
                int hour = hours.get(i % hours.size());
                futures.add(executor.submit(() -> compiled
                        .evaluate(MapEvalContext.builder().set("callTime.localHour", hour).build())
                        .size()));
            }
            for (var future : futures) {
                actual.add(future.get());
            }
        }

        for (int i = 0; i < actual.size(); i++) {
            assertEquals(expected.get(i % expected.size()), actual.get(i),
                    "concurrent evaluation diverged at index " + i);
        }
    }

    private static int indexOf(String ruleId) {
        List<Rule> rules = rulePackage.ruleSet().rules();
        for (int i = 0; i < rules.size(); i++) {
            if (rules.get(i).id().equals(ruleId)) {
                return i;
            }
        }
        return Integer.MAX_VALUE;
    }
}
