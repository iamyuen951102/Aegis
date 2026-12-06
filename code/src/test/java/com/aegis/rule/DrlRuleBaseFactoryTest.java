package com.aegis.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.kie.api.KieBase;
import org.kie.api.definition.rule.Rule;

/**
 * DRL 资源发现：不同子目录下的同名文件必须都生效（曾经会互相覆盖）
 */
class DrlRuleBaseFactoryTest {

    @TempDir
    Path tempDir;

    private static String drl(String pkg, String ruleName, String ruleId) {
        return """
                package %s;
                import com.aegis.rule.fact.PrecheckFact;
                rule "%s"
                  @ruleId("%s")
                  @severity("LOW")
                  @message("m")
                  @legalBasis("内部测试依据")
                  @actions("AUDIT_ONLY")
                when
                  $f: PrecheckFact(localHour > 21)
                then
                end
                """.formatted(pkg, ruleName, ruleId);
    }

    @Test
    void loadsSameNamedDrlFromDifferentSubdirectories() throws IOException {
        // 目录结构：<temp>/rules/a/precheck.drl 与 <temp>/rules/b/precheck.drl
        Path rulesDir = tempDir.resolve("rules");
        Files.createDirectories(rulesDir.resolve("a"));
        Files.createDirectories(rulesDir.resolve("b"));
        Files.writeString(rulesDir.resolve("a/precheck.drl"),
                drl("aegis.rules.a", "A 规则", "DUP-A"), StandardCharsets.UTF_8);
        Files.writeString(rulesDir.resolve("b/precheck.drl"),
                drl("aegis.rules.b", "B 规则", "DUP-B"), StandardCharsets.UTF_8);

        KieBase kieBase = DrlRuleBaseFactory.fromClasspath(rulesDir.toUri() + "**/*.drl");
        new RuleMetadataResolver().validateAll(kieBase);

        Set<String> ruleIds = new LinkedHashSet<>();
        for (var pkg : kieBase.getKiePackages()) {
            for (Rule rule : pkg.getRules()) {
                ruleIds.add(String.valueOf(rule.getMetaData().get("ruleId")));
            }
        }
        assertEquals(Set.of("DUP-A", "DUP-B"), ruleIds);
    }

    @Test
    void rejectsEmptyLocationPattern() {
        assertThrows(IllegalArgumentException.class, () -> DrlRuleBaseFactory.fromClasspath(" "));
    }

    @Test
    void rejectsUnresolvablePattern() {
        assertThrows(IllegalStateException.class,
                () -> DrlRuleBaseFactory.fromClasspath("classpath*:rules-does-not-exist/**/*.drl"));
    }
}
