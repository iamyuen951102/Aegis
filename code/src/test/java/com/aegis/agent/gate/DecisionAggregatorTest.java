package com.aegis.agent.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.Block;
import com.aegis.domain.decision.DecisionResult;
import com.aegis.domain.decision.Pass;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import com.aegis.domain.decision.Warn;
import java.util.List;
import org.junit.jupiter.api.Test;

class DecisionAggregatorTest {

    private static RuleHit hit(String id, Severity severity) {
        return new RuleHit(id, severity, "msg", null, List.of(Action.BLOCK), null);
    }

    @Test
    void emptyHitsPass() {
        assertInstanceOf(Pass.class, DecisionAggregator.aggregate(List.of()));
        assertInstanceOf(Pass.class, DecisionAggregator.aggregate(null));
    }

    @Test
    void anyBlockHitsBlock() {
        DecisionResult result = DecisionAggregator.aggregate(List.of(
                hit("PC-002", Severity.LOW), hit("PC-001", Severity.BLOCK)));

        Block block = assertInstanceOf(Block.class, result);
        assertEquals(2, block.hits().size());
    }

    @Test
    void highWithoutBlockWarns() {
        assertInstanceOf(Warn.class, DecisionAggregator.aggregate(List.of(hit("RT-001", Severity.HIGH))));
    }

    @Test
    void blockWinsOverHigh() {
        assertInstanceOf(Block.class, DecisionAggregator.aggregate(List.of(
                hit("RT-001", Severity.HIGH), hit("PC-001", Severity.BLOCK))));
    }

    @Test
    void mediumAndLowOnlyPass() {
        assertInstanceOf(Pass.class, DecisionAggregator.aggregate(List.of(
                hit("RT-003", Severity.MEDIUM), hit("QA-001", Severity.LOW))));
    }
}
