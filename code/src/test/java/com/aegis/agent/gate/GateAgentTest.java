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
import com.aegis.rule.VersionSelector;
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
                  @legalBasis("内部测试依据")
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
        return new PrecheckCommand("demo", "case-1", "agent-1", hour, 0, requestedVersion);
    }

    @Test
    void blocksOutsideCallWindow() {
        GateDecision decision = agent(0, null, defaultCatalog()).precheck(command(22, null), com.aegis.infrastructure.cache.BlacklistState.CLEAR);

        assertInstanceOf(Block.class, decision.result());
        assertEquals("2.3.0", decision.ruleVersion());
        assertTrue(decision.hits().stream().anyMatch(hit -> hit.ruleId().equals("PC-001")));
    }

    @Test
    void passesInsideCallWindow() {
        GateDecision decision = agent(0, null, defaultCatalog()).precheck(command(12, null), com.aegis.infrastructure.cache.BlacklistState.CLEAR);

        assertInstanceOf(Pass.class, decision.result());
        assertTrue(decision.hits().isEmpty());
    }

    @Test
    void requestedVersionWinsOverDefault() {
        RuleBaseCatalog catalog = defaultCatalog();
        catalog.register("strict", strictKieBase("aegis.rules.strict"));
        // 显式版本默认不允许业务方自选（H-04）：受控回放场景需在白名单中登记
        GateAgent gateAgent = new GateAgent(
                new RuleExecutionService(catalog, new RuleMetadataResolver()),
                new VersionSelector(new TenantGrayRouter(0), "2.3.0", "", "strict"));

        GateDecision decision = gateAgent.precheck(command(21, "strict"), com.aegis.infrastructure.cache.BlacklistState.CLEAR);

        assertEquals("strict", decision.ruleVersion());
        assertInstanceOf(Block.class, decision.result(), "strict version blocks from 21");
    }

    @Test
    void grayVersionUsedWhenTenantIsInGray() {
        RuleBaseCatalog catalog = defaultCatalog();
        catalog.register("gray", strictKieBase("aegis.rules.gray"));
        GateAgent gateAgent = agent(100, "gray", catalog);

        GateDecision decision = gateAgent.precheck(command(21, null), com.aegis.infrastructure.cache.BlacklistState.CLEAR);

        assertEquals("gray", decision.ruleVersion());
        assertInstanceOf(Block.class, decision.result());
    }

    @Test
    void unknownRequestedVersionFailsFast() {
        GateAgent gateAgent = agent(0, null, defaultCatalog());

        // 未在白名单的显式版本在选版阶段即拒绝（不是等规则目录找不到才报错）
        assertThrows(com.aegis.rule.RuleVersionNotSelectableException.class,
                () -> gateAgent.precheck(command(22, "9.9.9"), com.aegis.infrastructure.cache.BlacklistState.CLEAR));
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
                  @legalBasis("内部测试依据")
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

        GateDecision decision = gateAgent.precheck(command(22, null), com.aegis.infrastructure.cache.BlacklistState.CLEAR);

        assertInstanceOf(Pass.class, decision.result(), "MEDIUM 不阻断");
        assertEquals(1, decision.hits().size(), "命中必须随 GateDecision 返回，否则审计丢失");
        assertEquals("PC-NOTE", decision.hits().get(0).ruleId());
    }

    @Test
    void resolveVersionRejectsUnlistedPinAndFallsBackWhenOmitted() {
        GateAgent gateAgent = agent(100, null, defaultCatalog());

        // 未配置 gray-version 时回落到默认版本
        assertEquals("2.3.0", gateAgent.resolveVersion("tenant-a", null));
        // 业务方不能自选未登记的版本（H-04）
        assertThrows(com.aegis.rule.RuleVersionNotSelectableException.class,
                () -> gateAgent.resolveVersion("tenant-a", "pinned"));

        // 受控回放：版本在白名单中时允许显式指定
        VersionSelector pinned = new VersionSelector(new TenantGrayRouter(100), "2.3.0", null, "pinned");
        assertEquals("pinned", pinned.select("tenant-a", "pinned"));
    }
}
