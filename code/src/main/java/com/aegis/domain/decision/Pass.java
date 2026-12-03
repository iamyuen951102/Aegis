package com.aegis.domain.decision;

import com.aegis.domain.model.DecisionId;
import java.time.Instant;

/**
 * 决策结果 - 通过
 */
public record Pass(
    DecisionId decisionId,
    Instant decidedAt
) implements DecisionResult {
    
    public static Pass now() {
        return new Pass(DecisionId.generate(), Instant.now());
    }
}
