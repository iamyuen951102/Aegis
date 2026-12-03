package com.aegis.api.dto;

import com.aegis.agent.gate.GateDecision;
import com.aegis.domain.decision.AllowDegraded;
import com.aegis.domain.decision.Block;
import com.aegis.domain.decision.DecisionResult;
import com.aegis.domain.decision.Pass;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Warn;
import java.time.Instant;
import java.util.List;

/**
 * POST /api/v1/precheck 响应
 *
 * 用扁平 DTO 而非直接序列化 sealed DecisionResult：
 * 1. 避免为 Jackson 配置多态类型判别，外部契约稳定
 * 2. 命中列表对所有结论都返回：Pass 时可能包含 MEDIUM/LOW 命中（仅记录、不阻断），
 *    因此"Pass"不等于"零命中"，审计必须看 hits 而不能只看 decision
 *
 * @param decision   PASS / BLOCK / WARN / ALLOW_DEGRADED
 * @param decisionId 决策 ID（ULID）
 * @param decidedAt  判定时间
 * @param ruleVersion 实际使用的规则版本
 * @param hits       规则命中明细
 */
public record PrecheckResponse(
        String decision,
        String decisionId,
        Instant decidedAt,
        String ruleVersion,
        List<HitView> hits
) {

    public record HitView(
            String ruleId,
            String severity,
            String message,
            String legalBasis,
            List<String> actions
    ) {
        static HitView from(RuleHit hit) {
            return new HitView(
                    hit.ruleId(),
                    hit.severity().name(),
                    hit.message(),
                    hit.legalBasis(),
                    hit.actions().stream().map(Enum::name).toList());
        }
    }

    public static PrecheckResponse from(GateDecision decision) {
        DecisionResult result = decision.result();
        return new PrecheckResponse(
                switch (result) {
                    case Pass ignored -> "PASS";
                    case Block ignored -> "BLOCK";
                    case Warn ignored -> "WARN";
                    case AllowDegraded ignored -> "ALLOW_DEGRADED";
                },
                result.decisionId().value(),
                result.decidedAt(),
                decision.ruleVersion(),
                decision.hits().stream().map(HitView::from).toList());
    }
}
