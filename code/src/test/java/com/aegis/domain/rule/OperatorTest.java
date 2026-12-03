package com.aegis.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class OperatorTest {

    @Test
    void parsesCamelCaseFromYaml() {
        assertEquals(Operator.NOT_BETWEEN, Operator.fromToken("notBetween"));
        assertEquals(Operator.CONTAINS_ANY, Operator.fromToken("containsAny"));
        assertEquals(Operator.NOT_MATCHES, Operator.fromToken("notMatches"));
    }

    @Test
    void parsesSnakeAndUpperCase() {
        assertEquals(Operator.NOT_BETWEEN, Operator.fromToken("NOT_BETWEEN"));
        assertEquals(Operator.GTE, Operator.fromToken("gte"));
        assertEquals(Operator.GTE, Operator.fromToken(" GTE "));
    }

    @Test
    void resolvesRegexAlias() {
        assertEquals(Operator.MATCHES, Operator.fromToken("regex"));
    }

    @Test
    void rejectsUnknownOperator() {
        IllegalArgumentException e =
                assertThrows(IllegalArgumentException.class, () -> Operator.fromToken("startsWith"));
        assertTrue(e.getMessage().contains("startsWith"));
        assertThrows(IllegalArgumentException.class, () -> Operator.fromToken("  "));
        assertThrows(IllegalArgumentException.class, () -> Operator.fromToken(null));
    }

    @Test
    void valueShapeRequirements() {
        assertTrue(Operator.BETWEEN.requiresCollectionValue());
        assertTrue(Operator.CONTAINS_ANY.requiresCollectionValue());
        assertFalse(Operator.EQ.requiresCollectionValue());
        assertTrue(Operator.MATCHES.requiresPatternValue());
        assertFalse(Operator.GT.requiresPatternValue());
    }
}
