package com.aegis.domain.decision;

import com.aegis.domain.model.DecisionId;
import java.time.Instant;
import java.util.List;

/**
 * 决策结果 - 警告
 */
public record Warn(
    DecisionId decisionId,
    Instant decidedAt,
    List<RuleHit> hits
) implements DecisionResult {
    
    public Warn {
        if (hits == null || hits.isEmpty()) {
            throw new IllegalArgumentException("Warn decision must have at least one rule hit");
        }
        hits = List.copyOf(hits);
    }
    
    public static Warn now(List<RuleHit> hits) {
        return new Warn(DecisionId.generate(), Instant.now(), hits);
    }
}
