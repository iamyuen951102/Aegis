package com.aegis.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.Severity;
import java.util.List;
import org.junit.jupiter.api.Test;

class RuleSetTest {

    private Rule rule(String id) {
        return new Rule(id, "name", Category.PROCESS, Severity.LOW,
                new FieldExpr("duration", Operator.LT, 30),
                "msg", null, List.of(Action.AUDIT_ONLY), null, null);
    }

    @Test
    void indexesRulesByIdAndKeepsDeclarationOrder() {
        RuleSet ruleSet = new RuleSet(List.of(rule("QA-002"), rule("QA-001")));

        assertEquals(2, ruleSet.size());
        assertEquals("QA-002", ruleSet.rules().get(0).id());
        assertEquals("QA-001", ruleSet.find("QA-001").orElseThrow().id());
        assertTrue(ruleSet.find("QA-999").isEmpty());
    }

    @Test
    void rejectsDuplicateRuleId() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new RuleSet(List.of(rule("QA-001"), rule("QA-001"))));

        assertTrue(e.getMessage().contains("QA-001"));
    }

    @Test
    void rejectsEmptyRuleSet() {
        assertThrows(IllegalArgumentException.class, () -> new RuleSet(List.of()));
        assertThrows(IllegalArgumentException.class, () -> new RuleSet(null));
    }

    @Test
    void indexPreservesDeclarationOrder() {
        RuleSet ruleSet = new RuleSet(List.of(rule("QA-003"), rule("QA-001"), rule("QA-002")));

        assertEquals(List.of("QA-003", "QA-001", "QA-002"), List.copyOf(ruleSet.index().keySet()));
    }

    @Test
    void ruleCopiesCollectionsAndDefaultsContextDeny() {
        List<Action> mutableActions = new java.util.ArrayList<>(List.of(Action.AUDIT_ONLY));
        Rule rule = new Rule("QA-003", "name", Category.PROCESS, Severity.LOW,
                new FieldExpr("duration", Operator.LT, 30), "msg", null, mutableActions, null, null);

        mutableActions.add(Action.ALERT);

        assertEquals(List.of(Action.AUDIT_ONLY), rule.actions());
        assertEquals(List.of(), rule.contextDeny());
        assertThrows(UnsupportedOperationException.class, () -> rule.actions().add(Action.BLOCK));
    }

    @Test
    void ruleValidatesRequiredFields() {
        assertThrows(IllegalArgumentException.class, () -> new Rule(" ", "name", Category.PROCESS,
                Severity.LOW, new FieldExpr("f", Operator.EQ, 1), "msg", null,
                List.of(Action.AUDIT_ONLY), null, null));
        assertThrows(IllegalArgumentException.class, () -> new Rule("QA-001", "name", Category.PROCESS,
                Severity.LOW, new FieldExpr("f", Operator.EQ, 1), "msg", null,
                List.of(), null, null));
    }
}
