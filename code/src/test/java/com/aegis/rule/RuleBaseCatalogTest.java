package com.aegis.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.kie.api.KieBase;

class RuleBaseCatalogTest {

    private static KieBase kieBase(String drlPackage) {
        String drl = """
                package %s;
                import com.aegis.rule.fact.PrecheckFact;
                rule "R"
                  @ruleId("R-001")
                  @severity("LOW")
                  @message("m")
                  @actions("AUDIT_ONLY")
                when
                  $f: PrecheckFact(localHour > 21)
                then
                end
                """.formatted(drlPackage);
        Map<String, String> drls = new LinkedHashMap<>();
        drls.put(drlPackage + ".drl", drl);
        return DrlRuleBaseFactory.fromDrlTexts(drls);
    }

    @Test
    void resolvesRegisteredVersions() {
        KieBase v1 = kieBase("aegis.rules.v1");
        KieBase v2 = kieBase("aegis.rules.v2");
        RuleBaseCatalog catalog = new RuleBaseCatalog("1.0", v1);
        catalog.register("2.0", v2);

        assertSame(v1, catalog.require("1.0"));
        assertSame(v2, catalog.require("2.0"));
        assertEquals("1.0", catalog.defaultVersion());
        assertEquals(Set.of("1.0", "2.0"), catalog.versions());
        assertEquals(2, catalog.size());
    }

    @Test
    void unknownVersionFailsFastWithoutLeakingVersionList() {
        RuleBaseCatalog catalog = new RuleBaseCatalog("1.0", kieBase("aegis.rules.only"));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> catalog.require("9.9"));
        assertTrue(e.getMessage().contains("9.9"));
        // 不回显已知版本：异常信息会经 API 返回，泄露灰度/预发版本号等于给出探测线索
        assertFalse(e.getMessage().contains("known versions"));
        assertFalse(e.getMessage().contains("1.0"));
    }

    @Test
    void registerReplacesExistingVersionForHotUpdate() {
        RuleBaseCatalog catalog = new RuleBaseCatalog("1.0", kieBase("aegis.rules.old"));
        KieBase replacement = kieBase("aegis.rules.newer");

        catalog.register("1.0", replacement);

        assertSame(replacement, catalog.require("1.0"));
        assertEquals(1, catalog.size());
    }

    @Test
    void defaultVersionCanBeSwitchedOnlyToKnownVersion() {
        RuleBaseCatalog catalog = new RuleBaseCatalog("1.0", kieBase("aegis.rules.a"));
        catalog.register("2.0", kieBase("aegis.rules.b"));

        catalog.setDefaultVersion("2.0");
        assertEquals("2.0", catalog.defaultVersion());

        assertThrows(IllegalStateException.class, () -> catalog.setDefaultVersion("3.0"));
        assertEquals("2.0", catalog.defaultVersion());
    }

    @Test
    void versionsViewIsImmutable() {
        RuleBaseCatalog catalog = new RuleBaseCatalog("1.0", kieBase("aegis.rules.ro"));

        assertThrows(UnsupportedOperationException.class, () -> catalog.versions().add("x"));
        assertFalse(catalog.contains("nope"));
        assertTrue(catalog.contains("1.0"));
    }

    @Test
    void rejectsBlankVersionAndNullKieBase() {
        RuleBaseCatalog catalog = new RuleBaseCatalog("1.0", kieBase("aegis.rules.reject"));

        assertThrows(IllegalArgumentException.class, () -> catalog.register(" ", kieBase("aegis.rules.x")));
        assertThrows(NullPointerException.class, () -> catalog.register("2.0", null));
        assertThrows(IllegalArgumentException.class, () -> catalog.require(null));
    }
}
