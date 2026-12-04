package com.aegis.agent.audit;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import java.util.List;

/**
 * 一条质检发现（会话 + 规则命中的审计视图）
 *
 * @param sessionId  会话
 * @param ruleId     规则
 * @param severity   严重度
 * @param message    质检结论
 * @param legalBasis 依据（可为 null）
 * @param actions    处置动作
 */
public record AuditFinding(
        String sessionId,
        String ruleId,
        Severity severity,
        String message,
        String legalBasis,
        List<Action> actions) {

    public AuditFinding {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId cannot be blank");
        }
        if (ruleId == null || ruleId.isBlank()) {
            throw new IllegalArgumentException("ruleId cannot be blank");
        }
        actions = actions == null ? List.of() : List.copyOf(actions);
    }

    static AuditFinding from(String sessionId, RuleHit hit) {
        return new AuditFinding(sessionId, hit.ruleId(), hit.severity(), hit.message(),
                hit.legalBasis(), hit.actions());
    }
}
