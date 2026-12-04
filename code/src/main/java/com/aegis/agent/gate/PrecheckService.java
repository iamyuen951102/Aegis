package com.aegis.agent.gate;

import com.aegis.infrastructure.ledger.DecisionLedgerService;
import com.aegis.infrastructure.ledger.LedgerContext;
import com.aegis.infrastructure.metrics.AegisMetrics;
import com.aegis.domain.decision.AllowDegraded;
import com.aegis.domain.decision.Block;
import com.aegis.domain.decision.DecisionResult;
import com.aegis.domain.decision.Pass;
import com.aegis.domain.decision.Warn;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 事前闸门应用服务：判定 + 留痕
 *
 * 与 GateAgent 的分工：
 * - GateAgent 只做规则判定（纯计算，便于单测，不碰数据库）
 * - PrecheckService 负责编排：计时、落库留痕（决定 API 语义的边界在这里）
 */
@Service
public class PrecheckService {

    private final GateAgent gateAgent;
    private final DecisionLedgerService ledgerService;
    private final boolean ledgerEnabled;
    private final AegisMetrics metrics;

    @Autowired
    public PrecheckService(
            GateAgent gateAgent,
            DecisionLedgerService ledgerService,
            @Value("${aegis.ledger.enabled:true}") boolean ledgerEnabled,
            AegisMetrics metrics) {
        this.gateAgent = gateAgent;
        this.ledgerService = ledgerService;
        this.ledgerEnabled = ledgerEnabled;
        this.metrics = metrics;
    }

    /** 轻量装配（单测用）：不接指标注册表 */
    public PrecheckService(GateAgent gateAgent, DecisionLedgerService ledgerService, boolean ledgerEnabled) {
        this(gateAgent, ledgerService, ledgerEnabled, AegisMetrics.noop());
    }

    public GateDecision precheck(PrecheckCommand command) {
        long start = System.nanoTime();
        GateDecision decision = gateAgent.precheck(command);
        long elapsedNanos = System.nanoTime() - start;
        long costMs = elapsedNanos / 1_000_000L;
        metrics.precheck(elapsedNanos, resultCode(decision.result()));

        if (ledgerEnabled) {
            ledgerService.append(decision, new LedgerContext(
                    command.tenantId(),
                    "CASE",
                    command.caseId(),
                    "PRECHECK",
                    PrecheckSnapshot.from(command),
                    costMs));
        }
        return decision;
    }

    /** 指标标签用结论码（与 API 响应同一套文案，避免两处口径） */
    private static String resultCode(DecisionResult result) {
        return switch (result) {
            case Pass ignored -> "PASS";
            case Block ignored -> "BLOCK";
            case Warn ignored -> "WARN";
            case AllowDegraded ignored -> "ALLOW_DEGRADED";
        };
    }
}
