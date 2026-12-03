package com.aegis.domain.decision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 验证"决策一旦做出即不可变"这一核心承诺：
 * 调用方持有的可变 List 不能影响已构造的决策对象。
 */
class DecisionImmutabilityTest {

    private RuleHit ruleHit() {
        return new RuleHit("PC-001", Severity.BLOCK, "msg", "legal", List.of(Action.BLOCK), "snip");
    }

    @Test
    void ruleHitCopiesActionsDefensively() {
        List<Action> mutable = new ArrayList<>(List.of(Action.BLOCK));
        RuleHit hit = new RuleHit("PC-001", Severity.BLOCK, "msg", "legal", mutable, "snip");

        mutable.add(Action.ALERT);

        assertEquals(List.of(Action.BLOCK), hit.actions());
        assertThrows(UnsupportedOperationException.class, () -> hit.actions().add(Action.ALERT));
    }

    @Test
    void blockCopiesHitsDefensively() {
        List<RuleHit> mutable = new ArrayList<>(List.of(ruleHit()));
        Block block = Block.now(mutable);

        mutable.clear();

        assertEquals(1, block.hits().size());
    }

    @Test
    void warnCopiesHitsDefensively() {
        List<RuleHit> mutable = new ArrayList<>(List.of(ruleHit()));
        Warn warn = Warn.now(mutable);

        mutable.remove(0);

        assertEquals(1, warn.hits().size());
    }

    @Test
    void blockRequiresAtLeastOneHit() {
        assertThrows(IllegalArgumentException.class, () -> Block.now(List.of()));
    }
}
