package com.aegis.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.domain.decision.RuleHit;
import com.aegis.rule.fact.PrecheckFact;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.kie.api.KieBase;

/**
 * 版本化执行：会话固化版本、热更新感知
 *
 * 场景：v1 规则为 hour > 21 拦截；v2 规则收紧为 hour > 20。
 * 同一 Fact(hour=21) 在两个版本下结果必须不同。
 */
class RuleExecutionServiceVersionTest {

    private static KieBase kieBase(int blockFromHour, String drlPackage) {
        String drl = """
                package %s;
                import com.aegis.rule.fact.PrecheckFact;
                rule "PC-001"
                  @ruleId("PC-001")
                  @severity("BLOCK")
                  @message("window")
                  @legalBasis("内部测试依据")
                  @actions("BLOCK")
                when
                  $f: PrecheckFact(localHour > %d)
                then
                end
                """.formatted(drlPackage, blockFromHour);
        Map<String, String> drls = new LinkedHashMap<>();
        drls.put(drlPackage + ".drl", drl);
        return DrlRuleBaseFactory.fromDrlTexts(drls);
    }

    private static PrecheckFact fact(int hour) {
        return new PrecheckFact("t", "c", "a", hour, 0);
    }

    private static List<String> ids(List<RuleHit> hits) {
        return hits.stream().map(RuleHit::ruleId).toList();
    }

    @Test
    void evaluatesByExplicitVersion() {
        RuleBaseCatalog catalog = new RuleBaseCatalog("v1", kieBase(21, "aegis.rules.v1"));
        catalog.register("v2", kieBase(20, "aegis.rules.v2"));
        RuleExecutionService service = new RuleExecutionService(catalog, new RuleMetadataResolver());

        assertTrue(service.evaluate("v1", fact(21)).isEmpty(), "v1 blocks only after 21");
        assertEquals(List.of("PC-001"), ids(service.evaluate("v2", fact(21))), "v2 blocks from 21");
    }

    @Test
    void defaultsToCatalogDefaultVersion() {
        RuleBaseCatalog catalog = new RuleBaseCatalog("v2", kieBase(20, "aegis.rules.def"));
        RuleExecutionService service = new RuleExecutionService(catalog, new RuleMetadataResolver());

        assertEquals(List.of("PC-001"), ids(service.evaluate(fact(21))));
    }

    @Test
    void unknownVersionFailsFast() {
        RuleBaseCatalog catalog = new RuleBaseCatalog("v1", kieBase(21, "aegis.rules.unknown"));
        RuleExecutionService service = new RuleExecutionService(catalog, new RuleMetadataResolver());

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> service.evaluate("v9", fact(23)));
        assertTrue(e.getMessage().contains("v9"));
    }

    @Test
    void hotUpdateUnderSameVersionTakesEffect() {
        RuleBaseCatalog catalog = new RuleBaseCatalog("live", kieBase(21, "aegis.rules.live1"));
        RuleExecutionService service = new RuleExecutionService(catalog, new RuleMetadataResolver());

        assertTrue(service.evaluate("live", fact(21)).isEmpty());

        // 同版本原子替换 KieBase：执行服务应重建会话并按新规则判定
        catalog.register("live", kieBase(20, "aegis.rules.live2"));

        assertEquals(List.of("PC-001"), ids(service.evaluate("live", fact(21))));
    }

    @Test
    void warmUpCoversAllVersionsWithoutHits() {
        RuleBaseCatalog catalog = new RuleBaseCatalog("v1", kieBase(21, "aegis.rules.warm1"));
        catalog.register("v2", kieBase(20, "aegis.rules.warm2"));
        RuleExecutionService service = new RuleExecutionService(catalog, new RuleMetadataResolver());

        // 预热不应抛异常，且预热输入不命中任何规则
        service.warmUp();

        assertTrue(service.evaluate("v1", fact(12)).isEmpty());
        assertTrue(service.evaluate("v2", fact(12)).isEmpty());
    }

    @Test
    void repeatedEvaluationsAreConsistent() {
        RuleBaseCatalog catalog = new RuleBaseCatalog("v2", kieBase(20, "aegis.rules.repeat"));
        RuleExecutionService service = new RuleExecutionService(catalog, new RuleMetadataResolver());

        for (int i = 0; i < 100; i++) {
            assertEquals(List.of("PC-001"), ids(service.evaluate("v2", fact(21))));
            assertTrue(service.evaluate("v2", fact(20)).isEmpty());
        }
    }
}
