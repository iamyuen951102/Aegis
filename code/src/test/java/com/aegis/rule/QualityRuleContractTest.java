package com.aegis.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import com.aegis.rule.fact.AuditFact;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.kie.api.KieBase;

/**
 * 事后质检规则契约测试（QA-001~003）
 */
class QualityRuleContractTest {

    private static RuleExecutionService service;

    @BeforeAll
    static void load() {
        KieBase kieBase = DrlRuleBaseFactory.fromClasspath("classpath*:rules/**/*.drl");
        new RuleMetadataResolver().validateAll(kieBase);
        service = new RuleExecutionService(kieBase, new RuleMetadataResolver());
    }

    private static AuditFact audit(String head60s, String head120s, long duration, String status) {
        return new AuditFact("s-1", head60s, head120s, duration, status);
    }

    private static List<String> ids(List<RuleHit> hits) {
        return hits.stream().map(RuleHit::ruleId).sorted().toList();
    }

    @Test
    void qa001FlagsMissingIdentityStatement() {
        List<String> hitIds = ids(service.evaluate(
                audit("你欠的钱什么时候还", "你欠的钱什么时候还", 60, "COMPLETED")));

        assertTrue(hitIds.contains("QA-001"), "expected QA-001 in " + hitIds);
    }

    @Test
    void qa001PassesWhenIdentityAndVerificationPresent() {
        // 同时满足 QA-001（表明身份）与 QA-002（核实身份）时不产生任何命中
        assertTrue(service.evaluate(
                audit("我是XX公司的客服，请问您是张三先生吗",
                        "我是XX公司的客服，请问您是张三先生吗", 60, "COMPLETED")).isEmpty());
    }

    @Test
    void qa001DoesNotFireWhenIdentityStatedEvenIfQA002Fires() {
        List<String> hitIds = ids(service.evaluate(
                audit("我是XX公司的客服", "你欠的钱什么时候还", 60, "COMPLETED")));

        assertFalse(hitIds.contains("QA-001"), "QA-001 should not fire: " + hitIds);
    }

    @Test
    void qa001SkipsWhenTranscriptMissing() {
        // 未采集转写时不应因空值误报
        assertTrue(service.evaluate(audit(null, null, 60, "COMPLETED")).isEmpty());
    }

    @Test
    void qa002FlagsMissingIdentityVerification() {
        List<String> hitIds = ids(service.evaluate(
                audit("我是XX公司的客服", "你欠的钱什么时候还", 90, "COMPLETED")));

        assertTrue(hitIds.contains("QA-002"), "expected QA-002 in " + hitIds);
    }

    @Test
    void qa002PassesWhenVerificationAsked() {
        assertTrue(service.evaluate(
                audit("我是XX公司的客服", "请问您是张三先生吗", 90, "COMPLETED")).isEmpty());
    }

    @Test
    void qa003FlagsShortCompletedCall() {
        assertEquals(List.of("QA-003"), ids(service.evaluate(audit(null, null, 20, "COMPLETED"))));
    }

    @Test
    void qa003IgnoresLongOrActiveCall() {
        assertTrue(service.evaluate(audit(null, null, 20, "ACTIVE")).isEmpty());
        assertTrue(service.evaluate(audit(null, null, 60, "COMPLETED")).isEmpty());
        assertTrue(service.evaluate(audit(null, null, 30, "COMPLETED")).isEmpty());
    }

    @Test
    void hitCarriesAuditMetadata() {
        RuleHit hit = service.evaluate(audit(null, null, 20, "COMPLETED")).get(0);

        assertEquals("QA-003", hit.ruleId());
        assertEquals(Severity.LOW, hit.severity());
        assertEquals(List.of(Action.AUDIT_ONLY), hit.actions());
    }
}
