package com.aegis.domain.decision;

import com.aegis.domain.model.DecisionId;
import java.time.Instant;
import java.util.List;

/**
 * 决策结果 - 阻止
 */
public record Block(
    DecisionId decisionId,
    Instant decidedAt,
    List<RuleHit> hits
) implements DecisionResult {
    
    public Block {
        if (hits == null || hits.isEmpty()) {
            throw new IllegalArgumentException("Block decision must have at least one rule hit");
        }
        hits = List.copyOf(hits);
    }
    
    public static Block now(List<RuleHit> hits) {
        return new Block(DecisionId.generate(), Instant.now(), hits);
    }
}
