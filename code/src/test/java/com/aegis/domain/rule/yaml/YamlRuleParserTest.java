package com.aegis.domain.rule.yaml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.Severity;
import com.aegis.domain.rule.AllExpr;
import com.aegis.domain.rule.Category;
import com.aegis.domain.rule.FieldExpr;
import com.aegis.domain.rule.Operator;
import com.aegis.domain.rule.ParsedRulePackage;
import com.aegis.domain.rule.Rule;
import java.util.List;
import org.junit.jupiter.api.Test;

class YamlRuleParserTest {

    private final YamlRuleParser parser = new YamlRuleParser();

    @Test
    void loadsClasspathRulePackage() {
        ParsedRulePackage parsed = parser.parseClasspath("rules/collection-compliance-v2.3.0.yml");

        assertEquals("collection-compliance", parsed.meta().key());
        assertEquals("2.3.0", parsed.meta().version());
        assertEquals("demo", parsed.meta().tenant());
        assertEquals(10, parsed.ruleSet().size());
    }

    @Test
    void parsesSimpleFieldRule() {
        Rule rule = parser.parseClasspath("rules/collection-compliance-v2.3.0.yml")
                .ruleSet().find("PC-001").orElseThrow();

        assertEquals("禁呼时段", rule.name());
        assertEquals(Category.TIME_WINDOW, rule.category());
        assertEquals(Severity.BLOCK, rule.severity());
        assertEquals(List.of(Action.BLOCK), rule.actions());
        assertEquals("互联网金融逾期债务催收自律公约 第7条", rule.legalBasis());

        FieldExpr when = assertInstanceOf(FieldExpr.class, rule.when());
        assertEquals("callTime.localHour", when.field());
        assertEquals(Operator.NOT_BETWEEN, when.op());
        assertEquals(List.of(8, 21), when.value());
    }

    @Test
    void parsesAllExprWithNestedFields() {
        Rule rule = parser.parseClasspath("rules/collection-compliance-v2.3.0.yml")
                .ruleSet().find("RT-002").orElseThrow();

        AllExpr all = assertInstanceOf(AllExpr.class, rule.when());
        assertEquals(2, all.children().size());
        assertTrue(all.children().stream().allMatch(FieldExpr.class::isInstance));
    }

    @Test
    void parsesRegexAliasAndMultilineScript() {
        Rule rule = parser.parseClasspath("rules/collection-compliance-v2.3.0.yml")
                .ruleSet().find("RT-003").orElseThrow();

        FieldExpr when = assertInstanceOf(FieldExpr.class, rule.when());
        assertEquals(Operator.MATCHES, when.op());
        assertTrue(rule.suggestScript().contains("标准话术"));
        assertEquals(List.of(Action.ALERT, Action.SUGGEST_SCRIPT), rule.actions());
    }

    @Test
    void parsesContextDenyList() {
        Rule rule = parser.parseClasspath("rules/collection-compliance-v2.3.0.yml")
                .ruleSet().find("RT-001").orElseThrow();

        assertEquals(List.of("客户方陈述", "复述客户原话", "客户说"), rule.contextDeny());
    }

    @Test
    void parsesInlineYamlText() {
        String yaml = """
                package:
                  key: smoke
                  version: 1.0.0
                  tenant: t1
                rules:
                  - id: SM-001
                    name: 冒烟
                    category: process
                    severity: low
                    when:
                      field: duration
                      op: lt
                      value: 5
                    message: 太短
                    actions: [AUDIT_ONLY]
                """;

        ParsedRulePackage parsed = parser.parse(yaml);

        assertEquals(1, parsed.ruleSet().size());
        assertEquals(Category.PROCESS, parsed.ruleSet().rules().get(0).category());
        assertEquals(Severity.LOW, parsed.ruleSet().rules().get(0).severity());
    }

    @Test
    void parsesAnyAndNotExpressions() {
        String yaml = """
                package: {key: nested, version: 1.0.0, tenant: t1}
                rules:
                  - id: SM-002
                    name: 嵌套
                    category: PROCESS
                    severity: MEDIUM
                    when:
                      any:
                        - not:
                            field: inBlacklist
                            op: eq
                            value: true
                        - all:
                            - field: duration
                              op: gte
                              value: 10
                    message: nested
                    actions: [ALERT]
                """;

        Rule rule = parser.parse(yaml).ruleSet().rules().get(0);
        assertInstanceOf(com.aegis.domain.rule.AnyExpr.class, rule.when());
    }

    @Test
    void rejectsDuplicateRuleId() {
        String yaml = """
                package: {key: dup, version: 1.0.0, tenant: t1}
                rules:
                  - id: SM-001
                    name: a
                    category: PROCESS
                    severity: LOW
                    when: {field: duration, op: lt, value: 5}
                    message: a
                    actions: [AUDIT_ONLY]
                  - id: SM-001
                    name: b
                    category: PROCESS
                    severity: LOW
                    when: {field: duration, op: lt, value: 5}
                    message: b
                    actions: [AUDIT_ONLY]
                """;

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> parser.parse(yaml));
        assertTrue(e.getMessage().contains("SM-001"));
    }

    @Test
    void rejectsUnknownOperatorWithRuleLocation() {
        String yaml = """
                package: {key: bad, version: 1.0.0, tenant: t1}
                rules:
                  - id: SM-003
                    name: 坏规则
                    category: PROCESS
                    severity: LOW
                    when: {field: duration, op: startsWith, value: 5}
                    message: bad
                    actions: [AUDIT_ONLY]
                """;

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> parser.parse(yaml));
        assertTrue(e.getMessage().contains("startsWith"));
        assertTrue(e.getMessage().contains("SM-003"));
    }

    @Test
    void rejectsMissingPackageSection() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> parser.parse("rules: []"));
        assertTrue(e.getMessage().contains("package"));
    }

    @Test
    void rejectsMissingActions() {
        String yaml = """
                package: {key: noact, version: 1.0.0, tenant: t1}
                rules:
                  - id: SM-004
                    name: 无动作
                    category: PROCESS
                    severity: LOW
                    when: {field: duration, op: lt, value: 5}
                    message: no actions
                """;

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> parser.parse(yaml));
        assertTrue(e.getMessage().contains("action"));
    }

    @Test
    void rejectsBetweenWithoutTwoBoundaries() {
        String yaml = """
                package: {key: badrange, version: 1.0.0, tenant: t1}
                rules:
                  - id: SM-005
                    name: 坏区间
                    category: TIME_WINDOW
                    severity: BLOCK
                    when: {field: hour, op: between, value: [8]}
                    message: bad range
                    actions: [BLOCK]
                """;

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> parser.parse(yaml));
        assertTrue(e.getMessage().contains("SM-005"));
    }

    @Test
    void reportsDuplicateRuleIdWithIndexes() {
        String yaml = """
                package: {key: dup2, version: 1.0.0, tenant: t1}
                rules:
                  - {id: SM-010, name: a, category: PROCESS, severity: LOW,
                     when: {field: duration, op: lt, value: 5}, message: a, actions: [AUDIT_ONLY]}
                  - {id: SM-010, name: b, category: PROCESS, severity: LOW,
                     when: {field: duration, op: lt, value: 5}, message: b, actions: [AUDIT_ONLY]}
                """;

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> parser.parse(yaml));

        assertTrue(e.getMessage().contains("rules[1]"));
        assertTrue(e.getMessage().contains("SM-010"));
    }

    @Test
    void rejectsMissingValue() {
        String yaml = """
                package: {key: noval, version: 1.0.0, tenant: t1}
                rules:
                  - {id: SM-011, name: a, category: PROCESS, severity: LOW,
                     when: {field: duration, op: lt}, message: a, actions: [AUDIT_ONLY]}
                """;

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> parser.parse(yaml));
        assertTrue(e.getMessage().contains("value"));
    }

    @Test
    void rejectsNullValue() {
        String yaml = """
                package: {key: nullval, version: 1.0.0, tenant: t1}
                rules:
                  - {id: SM-012, name: a, category: PROCESS, severity: LOW,
                     when: {field: duration, op: lt, value: null}, message: a, actions: [AUDIT_ONLY]}
                """;

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> parser.parse(yaml));
        assertTrue(e.getMessage().contains("value"));
    }

    @Test
    void rejectsNonTextSeverity() {
        String yaml = """
                package: {key: badsev, version: 1.0.0, tenant: t1}
                rules:
                  - {id: SM-013, name: a, category: PROCESS, severity: 3,
                     when: {field: duration, op: lt, value: 5}, message: a, actions: [AUDIT_ONLY]}
                """;

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> parser.parse(yaml));
        assertTrue(e.getMessage().contains("severity"));
    }

    @Test
    void rejectsBlankYaml() {
        assertThrows(IllegalArgumentException.class, () -> parser.parse("  "));
    }

    @Test
    void rejectsMissingClasspathResource() {
        assertThrows(IllegalArgumentException.class,
                () -> parser.parseClasspath("rules/not-exists.yml"));
    }
}
