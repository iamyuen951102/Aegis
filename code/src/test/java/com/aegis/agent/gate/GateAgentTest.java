package com.aegis.agent.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.domain.decision.Block;
import com.aegis.domain.decision.Pass;
import com.aegis.rule.DrlRuleBaseFactory;
import com.aegis.rule.RuleBaseCatalog;
import com.aegis.rule.RuleExecutionService;
import com.aegis.rule.RuleMetadataResolver;
import com.aegis.rule.TenantGrayRouter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.kie.api.KieBase;

class GateAgentTest {

    private static KieBase strictKieBase(String pkg) {
        String drl = """
                package %s;
                import com.aegis.rule.fact.PrecheckFact;
                rule "PC-001"
                  @ruleId("PC-001")
                  @severity("BLOCK")
                  @message("strict window")
                  @actions("BLOCK")
                when
                  $f: PrecheckFact(localHour > 20)
                then
                end
                """.formatted(pkg);
        Map<String, String> drls = new LinkedHashMap<>();
        drls.put(pkg + ".drl", drl);
        return DrlRuleBaseFactory.fromDrlTexts(drls);
    }

    private static GateAgent agent(int grayPercent, String grayVersion, RuleBaseCatalog catalog) {
        return new GateAgent(
                new RuleExecutionService(catalog, new RuleMetadataResolver()),
                new TenantGrayRouter(grayPercent),
                "2.3.0",
                grayVersion);
    }

    private static RuleBaseCatalog defaultCatalog() {
        KieBase kieBase = DrlRuleBaseFactory.fromClasspath("classpath*:rules/**/*.drl");
        new RuleMetadataResolver().validateAll(kieBase);
        return new RuleBaseCatalog("2.3.0", kieBase);
    }

    private static PrecheckCommand command(int hour, String requestedVersion) {
        return new PrecheckCommand("demo", "case-1", "agent-1", hour, 0, false, requestedVersion);
    }

    @Test
    void blocksOutsideCallWindow() {
        GateDecision decision = agent(0, null, defaultCatalog()).precheck(command(22, null));

        assertInstanceOf(Block.class, decision.result());
        assertEquals("2.3.0", decision.ruleVersion());
        assertTrue(decision.hits().stream().anyMatch(hit -> hit.ruleId().equals("PC-001")));
    }

    @Test
    void passesInsideCallWindow() {
        GateDecision decision = agent(0, null, defaultCatalog()).precheck(command(12, null));

        assertInstanceOf(Pass.class, decision.result());
        assertTrue(decision.hits().isEmpty());
    }

    @Test
    void requestedVersionWinsOverDefault() {
        RuleBaseCatalog catalog = defaultCatalog();
        catalog.register("strict", strictKieBase("aegis.rules.strict"));
        GateAgent gateAgent = agent(0, null, catalog);

        GateDecision decision = gateAgent.precheck(command(21, "strict"));

        assertEquals("strict", decision.ruleVersion());
        assertInstanceOf(Block.class, decision.result(), "strict version blocks from 21");
    }

    @Test
    void grayVersionUsedWhenTenantIsInGray() {
        RuleBaseCatalog catalog = defaultCatalog();
        catalog.register("gray", strictKieBase("aegis.rules.gray"));
        GateAgent gateAgent = agent(100, "gray", catalog);

        GateDecision decision = gateAgent.precheck(command(21, null));

        assertEquals("gray", decision.ruleVersion());
        assertInstanceOf(Block.class, decision.result());
    }

    @Test
    void unknownRequestedVersionFailsFast() {
        GateAgent gateAgent = agent(0, null, defaultCatalog());

        assertThrows(IllegalStateException.class, () -> gateAgent.precheck(command(22, "9.9.9")));
    }

    @Test
    void mediumHitYieldsPassButKeepsHitsForAudit() {
        String drl = """
                package aegis.rules.medium;
                import com.aegis.rule.fact.PrecheckFact;
                rule "PC-NOTE"
                  @ruleId("PC-NOTE")
                  @severity("MEDIUM")
                  @message("提示：非阻断风险")
                  @actions("AUDIT_ONLY")
                when
                  $f: PrecheckFact(localHour > 21)
                then
                end
                """;
        Map<String, String> drls = new LinkedHashMap<>();
        drls.put("medium.drl", drl);
        KieBase mediumBase = DrlRuleBaseFactory.fromDrlTexts(drls);
        RuleBaseCatalog catalog = new RuleBaseCatalog("medium", mediumBase);
        GateAgent gateAgent = new GateAgent(
                new RuleExecutionService(catalog, new RuleMetadataResolver()),
                new TenantGrayRouter(0), "medium", null);

        GateDecision decision = gateAgent.precheck(command(22, null));

        assertInstanceOf(Pass.class, decision.result(), "MEDIUM 不阻断");
        assertEquals(1, decision.hits().size(), "命中必须随 GateDecision 返回，否则审计丢失");
        assertEquals("PC-NOTE", decision.hits().get(0).ruleId());
    }

    @Test
    void resolveVersionFallsBackToActiveWhenNoGrayVersion() {
        GateAgent gateAgent = agent(100, null, defaultCatalog());

        assertEquals("2.3.0", gateAgent.resolveVersion("tenant-a", null));
        assertEquals("pinned", gateAgent.resolveVersion("tenant-a", "pinned"));
    }
}
