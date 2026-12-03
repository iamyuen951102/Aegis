package com.aegis.domain.decision;

import com.aegis.domain.model.DecisionId;
import java.time.Instant;

/**
 * 决策结果 - 允许但已降级
 * 
 * 用于预算耗尽、超时等场景，表示"宁可少检，不可延迟"
 */
public record AllowDegraded(
    DecisionId decisionId,
    Instant decidedAt,
    String reason
) implements DecisionResult {
    
    public AllowDegraded {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("AllowDegraded must have a reason");
        }
    }
    
    public static AllowDegraded now(String reason) {
        return new AllowDegraded(DecisionId.generate(), Instant.now(), reason);
    }
}
