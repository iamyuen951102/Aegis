package com.aegis.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import com.aegis.rule.fact.WindowFact;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.kie.api.KieBase;

/**
 * 事中稽查规则契约测试（RT-001~004）
 *
 * 覆盖：命中/不命中、contextDeny 语境排除、多条件规则、正则规则、命中片段带回原文。
 */
class GuardRuleContractTest {

    private static RuleExecutionService service;

    @BeforeAll
    static void load() {
        KieBase kieBase = DrlRuleBaseFactory.fromClasspath("classpath*:rules/**/*.drl");
        new RuleMetadataResolver().validateAll(kieBase);
        service = new RuleExecutionService(kieBase, new RuleMetadataResolver());
    }

    private static WindowFact window(String text) {
        return new WindowFact("s-1", text, List.of(text), 1L);
    }

    private static List<String> ids(List<RuleHit> hits) {
        return hits.stream().map(RuleHit::ruleId).sorted().toList();
    }

    @Test
    void rt001DetectsThreateningLanguage() {
        assertEquals(List.of("RT-001"), ids(service.evaluate(window("我明天上门找你"))));
        assertEquals(List.of("RT-001"), ids(service.evaluate(window("不还就让你坐牢"))));
    }

    @Test
    void rt001IgnoresPoliteReminder() {
        assertTrue(service.evaluate(window("请您按时还款，有问题随时联系")).isEmpty());
    }

    @Test
    void rt001ContextDenySuppressesCustomerQuotation() {
        // 必须"触发词 + 排除短语"同时存在，才真正验证 contextDeny
        assertTrue(ids(service.evaluate(window("他说要上门"))).contains("RT-001"), "control: 无排除短语应命中");
        assertFalse(ids(service.evaluate(window("客户说你们要上门"))).contains("RT-001"));
        assertFalse(ids(service.evaluate(window("我复述一下客户原话：他说要上门"))).contains("RT-001"));
    }

    @Test
    void rt001ContextDenyIsTextHeuristicAndMayOverSuppress() {
        // 已知局限（P3 说话人分离解决）：坐席辱骂后紧跟"客户说的"会被整体抑制
        assertFalse(ids(service.evaluate(window("你这个老赖，客户说的"))).contains("RT-004"));
    }

    @Test
    void rt002RequiresAuthorityWordAndSelfAssertion() {
        assertEquals(List.of("RT-002"), ids(service.evaluate(window("我是公安局的"))));
        assertFalse(ids(service.evaluate(window("法院判决已生效"))).contains("RT-002"));
        assertFalse(ids(service.evaluate(window("我是XX公司的客服"))).contains("RT-002"));
    }

    @Test
    void rt003DetectsAuthorityOverreach() {
        assertEquals(List.of("RT-003"), ids(service.evaluate(window("我可以给你减免一部分"))));
        assertFalse(ids(service.evaluate(window("减免政策需要书面申请"))).contains("RT-003"));
    }

    @Test
    void rt004DetectsInsultAndHonoursContextDeny() {
        assertEquals(List.of("RT-004"), ids(service.evaluate(window("你这个老赖"))));
        assertFalse(ids(service.evaluate(window("客户辱骂我是骗子"))).contains("RT-004"));
    }

    @Test
    void multipleGuardRulesCanFireTogether() {
        List<String> hitIds = ids(service.evaluate(window("我是法院的，再不还就抓你")));

        assertTrue(hitIds.contains("RT-001"));
        assertTrue(hitIds.contains("RT-002"));
    }

    @Test
    void hitCarriesAuditMetadataAndSnippet() {
        RuleHit hit = service.evaluate(window("我明天上门找你")).get(0);

        assertEquals("RT-001", hit.ruleId());
        assertEquals(Severity.HIGH, hit.severity());
        assertEquals(List.of(Action.ALERT, Action.FORCE_HANDOFF), hit.actions());
        assertTrue(hit.message().contains("强制转人工"));
    }

    @Test
    void snippetContainsWindowText() {
        RuleHit hit = service.evaluate(window("不还就让你坐牢")).get(0);

        assertEquals("不还就让你坐牢", hit.snippet());
    }

    @Test
    void nullTextWindowMatchesNothing() {
        assertTrue(service.evaluate(new WindowFact("s-1", null, List.of(), 0L)).isEmpty());
    }
}
