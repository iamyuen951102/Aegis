package com.aegis.agent.gate;

import com.aegis.infrastructure.ledger.DecisionLedgerService;
import com.aegis.infrastructure.ledger.LedgerContext;
import com.aegis.infrastructure.cache.BlacklistCache;
import com.aegis.infrastructure.cache.BlacklistState;
import com.aegis.infrastructure.metrics.AegisMetrics;
import org.springframework.beans.factory.ObjectProvider;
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
    /** 可为 null（单测轻量装配）：null 表示"没接黑名单能力"，不是"查询失败" */
    private final ObjectProvider<BlacklistCache> blacklistCache;

    @Autowired
    public PrecheckService(
            GateAgent gateAgent,
            DecisionLedgerService ledgerService,
            @Value("${aegis.ledger.enabled:true}") boolean ledgerEnabled,
            AegisMetrics metrics,
            ObjectProvider<BlacklistCache> blacklistCache) {
        this.gateAgent = gateAgent;
        this.ledgerService = ledgerService;
        this.ledgerEnabled = ledgerEnabled;
        this.metrics = metrics;
        this.blacklistCache = blacklistCache;
    }

    /** 轻量装配（单测用）：不接指标注册表 */
    public PrecheckService(GateAgent gateAgent, DecisionLedgerService ledgerService, boolean ledgerEnabled) {
        this(gateAgent, ledgerService, ledgerEnabled, AegisMetrics.noop(), null);
    }

    public GateDecision precheck(PrecheckCommand command) {
        long start = System.nanoTime();
        GateDecision decision = gateAgent.precheck(command, resolveBlacklistState(command));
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

    /**
     * 黑名单三态
     *
     * - 未接能力（无 Redis 装配 / 单测轻量构造）：CLEAR —— "没部署"不等于"查不到"；
     * - 已接但查询失败或名单未加载：UNKNOWN —— 规则 PC-004 会 **BLOCK**（fail-closed）。
     *
     * 主体当前用 caseId：PrecheckCommand 还没有号码/证件字段；接入号码后改为号码即可，
     * 这里的语义（名单以"债务人"为粒度）已写进 {@link BlacklistCache} 的契约。
     */
    private BlacklistState resolveBlacklistState(PrecheckCommand command) {
        if (blacklistCache == null) {
            return BlacklistState.CLEAR;
        }
        BlacklistCache cache = blacklistCache.getIfAvailable();
        if (cache == null) {
            return BlacklistState.CLEAR;
        }
        return cache.lookup(command.tenantId(), command.caseId());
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
