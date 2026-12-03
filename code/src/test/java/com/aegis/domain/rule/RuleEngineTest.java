package com.aegis.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
