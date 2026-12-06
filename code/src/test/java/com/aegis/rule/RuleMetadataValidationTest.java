package com.aegis.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.kie.api.KieBase;

/**
 * 规则元数据校验：坏 DRL 必须在加载期失败，而不是在呼叫链路上静默失效
 */
class RuleMetadataValidationTest {

    private static final String HEADER = """
            package aegis.rules.validation;

            import com.aegis.rule.fact.PrecheckFact;
            """;

    private static String rule(String metaAnnotations) {
        return HEADER + """
                rule "R-1"
                %s
                when
                  $f: PrecheckFact(localHour > 21)
                then
                end
                """.formatted(metaAnnotations);
    }

    private static String validMeta() {
        return """
                  @ruleId("V-001")
                  @severity("BLOCK")
                  @message("msg")
                  @legalBasis("内部测试依据")
                  @actions("BLOCK")
                """.stripTrailing();
    }

    private static KieBase build(String drl) {
        Map<String, String> drls = new LinkedHashMap<>();
        drls.put("validation.drl", drl);
        return DrlRuleBaseFactory.fromDrlTexts(drls);
    }

    @Test
    void acceptsCompleteMetadata() {
        KieBase kieBase = build(rule(validMeta()));
        new RuleMetadataResolver().validateAll(kieBase);

        assertEquals(1, kieBase.getKiePackages().stream().flatMap(p -> p.getRules().stream()).count());
    }

    @Test
    void parsesSeverityCaseInsensitively() {
        String drl = rule(validMeta().replace("@severity(\"BLOCK\")", "@severity(\"block\")"));
        KieBase kieBase = build(drl);
        new RuleMetadataResolver().validateAll(kieBase);

        RuleHit hit = new RuleExecutionService(kieBase, new RuleMetadataResolver())
                .evaluate(new com.aegis.rule.fact.PrecheckFact("t", "c", "a", 22, 0)).get(0);
        assertEquals(Severity.BLOCK, hit.severity());
    }

    @Test
    void parsesMultipleActions() {
        String drl = rule(validMeta().replace("@actions(\"BLOCK\")", "@actions(\"ALERT, FORCE_HANDOFF\")"));
        KieBase kieBase = build(drl);
        new RuleMetadataResolver().validateAll(kieBase);

        RuleHit hit = new RuleExecutionService(kieBase, new RuleMetadataResolver())
                .evaluate(new com.aegis.rule.fact.PrecheckFact("t", "c", "a", 22, 0)).get(0);
        assertEquals(java.util.List.of(Action.ALERT, Action.FORCE_HANDOFF), hit.actions());
    }

    @Test
    void rejectsMissingRuleId() {
        String drl = rule(validMeta().replace("  @ruleId(\"V-001\")\n", ""));
        KieBase kieBase = build(drl);

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new RuleMetadataResolver().validateAll(kieBase));
        assertTrue(e.getMessage().contains("ruleId"));
    }

    @Test
    void rejectsMissingLegalBasis() {
        // K-1：依据必填。没有法规依据的规则无法解释“为什么拦”，也无法在申诉时自证
        String drl = rule(validMeta().replace("  @legalBasis(\"内部测试依据\")\n", ""));
        KieBase kieBase = build(drl);

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new RuleMetadataResolver().validateAll(kieBase));
        assertTrue(e.getMessage().contains("legalBasis"));
    }

    @Test
    void rejectsUnknownSeverity() {
        String drl = rule(validMeta().replace("\"BLOCK\")\n  @message", "\"CRITICAL\")\n  @message"));
        KieBase kieBase = build(drl);

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new RuleMetadataResolver().validateAll(kieBase));
        assertTrue(e.getMessage().contains("CRITICAL"));
    }

    @Test
    void rejectsUnknownAction() {
        String drl = rule(validMeta().replace("@actions(\"BLOCK\")", "@actions(\"NUKE\")"));
        KieBase kieBase = build(drl);

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new RuleMetadataResolver().validateAll(kieBase));
        assertTrue(e.getMessage().contains("NUKE"));
    }

    @Test
    void rejectsEmptyActions() {
        String drl = rule(validMeta().replace("@actions(\"BLOCK\")", "@actions(\" \")"));
        KieBase kieBase = build(drl);

        assertThrows(IllegalStateException.class, () -> new RuleMetadataResolver().validateAll(kieBase));
    }

    @Test
    void rejectsDuplicateRuleIdAcrossPackages() {
        String first = """
                package aegis.rules.a;
                import com.aegis.rule.fact.PrecheckFact;
                rule "A"
                  @ruleId("DUP-001")
                  @severity("BLOCK")
                  @message("a")
                  @legalBasis("内部测试依据")
                  @actions("BLOCK")
                when
                  $f: PrecheckFact(localHour > 21)
                then
                end
                """;
        String second = first.replace("package aegis.rules.a;", "package aegis.rules.b;");

        Map<String, String> drls = new LinkedHashMap<>();
        drls.put("a.drl", first);
        drls.put("b.drl", second);
        KieBase kieBase = DrlRuleBaseFactory.fromDrlTexts(drls);

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new RuleMetadataResolver().validateAll(kieBase));
        assertTrue(e.getMessage().contains("DUP-001"));
    }

    @Test
    void rejectsDrlSyntaxErrorAtLoadTime() {
        String broken = "package aegis.rules.broken;\nrule \"X\"\nwhen\n  Broken(\n";

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> build(broken));
        assertTrue(e.getMessage().contains("DRL compilation failed"));
    }

    @Test
    void rejectsUnknownFactFieldAtLoadTime() {
        String drl = """
                package aegis.rules.typo;
                import com.aegis.rule.fact.PrecheckFact;
                rule "T"
                  @ruleId("T-001")
                  @severity("LOW")
                  @message("m")
                  @legalBasis("内部测试依据")
                  @actions("AUDIT_ONLY")
                when
                  $f: PrecheckFact(localHourr > 21)
                then
                end
                """;

        // 类型化 Fact 的价值：字段拼写错误在 KieBase 构建期就报错
        assertThrows(IllegalStateException.class, () -> build(drl));
    }

    @Test
    void rejectsMissingDrlResource() {
        assertThrows(IllegalStateException.class,
                () -> DrlRuleBaseFactory.fromClasspath("classpath*:no-such-rules/**/*.drl"));
    }

    @Test
    void rejectsEmptyDrlTexts() {
        assertThrows(IllegalArgumentException.class,
                () -> DrlRuleBaseFactory.fromDrlTexts(Map.of()));
    }
}
