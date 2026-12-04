package com.aegis.agent.gate;

import com.aegis.infrastructure.ledger.DecisionLedgerService;
import com.aegis.infrastructure.ledger.LedgerContext;
import com.aegis.infrastructure.cache.BlacklistCache;
import com.aegis.infrastructure.cache.BlacklistState;
import com.aegis.infrastructure.limiter.FrequencyDecision;
import com.aegis.infrastructure.limiter.FrequencyLimiter;
import com.aegis.infrastructure.limiter.FrequencyRule;
import com.aegis.infrastructure.limiter.FrequencyWindows;
import com.aegis.infrastructure.metrics.AegisMetrics;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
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
    private final ObjectProvider<FrequencyLimiter> frequencyLimiter;
    private final int dailyCaseLimit;
    private final ZoneId businessZone;
    private final boolean limiterFailClosed;

    @Autowired
    public PrecheckService(
            GateAgent gateAgent,
            DecisionLedgerService ledgerService,
            @Value("${aegis.ledger.enabled:true}") boolean ledgerEnabled,
            AegisMetrics metrics,
            ObjectProvider<BlacklistCache> blacklistCache,
            ObjectProvider<FrequencyLimiter> frequencyLimiter,
            @Value("${aegis.limiter.precheck.daily-case-limit:3}") int dailyCaseLimit,
            @Value("${aegis.limiter.precheck.zone:Asia/Shanghai}") String businessZone,
            @Value("${aegis.limiter.precheck.fail-closed-on-error:true}") boolean limiterFailClosed) {
        this.gateAgent = gateAgent;
        this.ledgerService = ledgerService;
        this.ledgerEnabled = ledgerEnabled;
        this.metrics = metrics;
        this.blacklistCache = blacklistCache;
        this.frequencyLimiter = frequencyLimiter;
        this.dailyCaseLimit = dailyCaseLimit;
        this.businessZone = ZoneId.of(businessZone);
        this.limiterFailClosed = limiterFailClosed;
    }

    /** 轻量装配（单测用）：不接指标注册表 */
    public PrecheckService(GateAgent gateAgent, DecisionLedgerService ledgerService, boolean ledgerEnabled) {
        this(gateAgent, ledgerService, ledgerEnabled, AegisMetrics.noop(), null, null, 3, "Asia/Shanghai", true);
    }

    public GateDecision precheck(PrecheckCommand command) {
        long start = System.nanoTime();
        GateDecision decision = gateAgent.precheck(
                command, resolveBlacklistState(command), isFrequencyExceeded(command));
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
        return aggregate(cache, command);
    }

    /**
     * 多维度取"最严"结论
     *
     * 一个债务人可能有多个案件、多个号码，任一维度命中即拦；
     * 没有任何维度命中但有任一维度查不到，也按 UNKNOWN（fail-closed，规则 PC-004 拦截）。
     *
     * 维度键格式（预加载时必须按同样格式写入）：{@code case:<caseId>} / {@code name:<姓名>} / {@code phone:<号码>}
     */
    private static BlacklistState aggregate(BlacklistCache cache, PrecheckCommand command) {
        List<String> subjects = subjectKeys(command);
        boolean unknown = false;
        for (String subject : subjects) {
            BlacklistState state = cache.lookup(command.tenantId(), subject);
            if (state == BlacklistState.BLOCKED) {
                return BlacklistState.BLOCKED;
            }
            if (state == BlacklistState.UNKNOWN) {
                unknown = true;
            }
        }
        return unknown ? BlacklistState.UNKNOWN : BlacklistState.CLEAR;
    }

    private static List<String> subjectKeys(PrecheckCommand command) {
        List<String> subjects = new ArrayList<>(3);
        subjects.add("case:" + command.caseId());
        if (command.debtorName() != null && !command.debtorName().isBlank()) {
            subjects.add("name:" + command.debtorName().trim());
        }
        if (command.phone() != null && !command.phone().isBlank()) {
            subjects.add("phone:" + command.phone().trim());
        }
        return subjects;
    }

    /**
     * 服务端频次判定
     *
     * 调用方自报的 todayCallCount 可被绕过，故以限流器计数为准：超限 -> BLOCK（PC-005）。
     * 存储故障时默认**也拦**（fail-closed，`aegis.limiter.precheck.fail-closed-on-error`）：
     * 频次失守直接导致高频骚扰与客诉；如需改成放行，显式置 false。
     */
    private boolean isFrequencyExceeded(PrecheckCommand command) {
        if (frequencyLimiter == null) {
            return false;
        }
        FrequencyLimiter limiter = frequencyLimiter.getIfAvailable();
        if (limiter == null) {
            return false;
        }
        FrequencyRule rule = FrequencyWindows.daily("case-daily", dailyCaseLimit,
                LocalDate.now(businessZone), businessZone);
        FrequencyDecision decision = limiter.check(command.tenantId(), command.caseId(), List.of(rule));
        if (!decision.allowed()) {
            return true;
        }
        return decision.degraded() && limiterFailClosed;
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
