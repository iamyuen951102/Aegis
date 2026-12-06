package com.aegis.agent.gate;

import com.aegis.infrastructure.ledger.DecisionLedgerService;
import com.aegis.infrastructure.ledger.LedgerContext;
import com.aegis.infrastructure.cache.BlacklistCache;
import com.aegis.infrastructure.cache.BlacklistState;
import com.aegis.infrastructure.limiter.CallCooldown;
import com.aegis.infrastructure.limiter.CooldownReservation;
import com.aegis.infrastructure.limiter.FrequencyDecision;
import com.aegis.infrastructure.limiter.FrequencyLimiter;
import com.aegis.infrastructure.limiter.FrequencyRule;
import com.aegis.infrastructure.limiter.FrequencyWindows;
import com.aegis.infrastructure.metrics.AegisMetrics;
import java.time.Duration;
import java.time.ZonedDateTime;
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
    private final ObjectProvider<CallCooldown> callCooldown;
    private final PrecheckLimitsHolder limitsHolder;

    @Autowired
    public PrecheckService(
            GateAgent gateAgent,
            DecisionLedgerService ledgerService,
            @Value("${aegis.ledger.enabled:true}") boolean ledgerEnabled,
            AegisMetrics metrics,
            ObjectProvider<BlacklistCache> blacklistCache,
            ObjectProvider<FrequencyLimiter> frequencyLimiter,
            ObjectProvider<CallCooldown> callCooldown,
            PrecheckLimitsHolder limitsHolder) {
        this.gateAgent = gateAgent;
        this.ledgerService = ledgerService;
        this.ledgerEnabled = ledgerEnabled;
        this.metrics = metrics;
        this.blacklistCache = blacklistCache;
        this.frequencyLimiter = frequencyLimiter;
        this.callCooldown = callCooldown;
        this.limitsHolder = limitsHolder;
    }

    /** 轻量装配（单测用）：不接指标注册表 */
    public PrecheckService(GateAgent gateAgent, DecisionLedgerService ledgerService, boolean ledgerEnabled) {
        this(gateAgent, ledgerService, ledgerEnabled, AegisMetrics.noop(), null, null, null,
                new PrecheckLimitsHolder(new PrecheckLimits(3, 3, 2, 2, 3, 1, 120, 60, 1, 12,
                        java.time.ZoneId.of("Asia/Shanghai"), true)));
    }

    public GateDecision precheck(PrecheckCommand command) {
        return precheckWithReservation(command).decision();
    }

    /**
     * 事前闸门判定 + 冷却预约所有权令牌（F-3）
     *
     * 冷却占位在判定过程中完成，因此只有这里能拿到 token；调用方把它回传给
     * {@code DELETE /api/v1/cooldown/{tenantId}}，才能释放**自己这次**预约。
     * 判定被拦（BLOCK）时不返回 token：此时不应释放占位。
     */
    public PrecheckOutcome precheckWithReservation(PrecheckCommand command) {
        long start = System.nanoTime();
        FrequencyCheck frequency = frequencyCheck(command);
        GateDecision decision = gateAgent.precheck(
                command, resolveBlacklistState(command), frequency.exceeded());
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
        // 被拦时不交出 token：占位应自然过期，而不是提示调用方去“释放”一个被拒的预约
        String token = decision.result() instanceof com.aegis.domain.decision.Block
                ? null
                : frequency.cooldownToken();
        return new PrecheckOutcome(decision, token);
    }

    /**
     * 闸门判定结果 + 可选的冷却预约令牌
     *
     * @param decision      判定结论
     * @param cooldownToken 预约所有权令牌；未启用冷却/被拦/存储不可用时为 null
     */
    public record PrecheckOutcome(GateDecision decision, String cooldownToken) {

        public PrecheckOutcome {
            if (decision == null) {
                throw new IllegalArgumentException("decision cannot be null");
            }
        }
    }

    /** 频次与冷却的合并结论 */
    private record FrequencyCheck(boolean exceeded, String cooldownToken) {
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
    private FrequencyCheck frequencyCheck(PrecheckCommand command) {
        PrecheckLimits limits = limitsHolder.current();
        boolean exceeded = false;
        if (frequencyLimiter != null) {
            FrequencyLimiter limiter = frequencyLimiter.getIfAvailable();
            if (limiter != null) {
                ZonedDateTime now = ZonedDateTime.now(limits.zone());
                // 案件维度：同一债务人可能有多个案件，案件维度只约束"这一案"
                exceeded |= exceeded(limiter, command, limits, "case", "case:" + command.caseId(), now,
                        limits.caseDaily(), limits.caseWindowHours(), limits.caseWindowLimit());
                if (hasText(command.phone())) {
                    exceeded |= exceeded(limiter, command, limits, "phone", "phone:" + command.phone().trim(), now,
                            limits.phoneDaily(), limits.phoneWindowHours(), limits.phoneWindowLimit());
                }
                if (hasText(command.agentId())) {
                    exceeded |= exceeded(limiter, command, limits, "agent", "agent:" + command.agentId().trim(), now,
                            limits.agentDaily(), limits.agentWindowHours(), limits.agentWindowLimit());
                }
            }
        }
        // 同号码最小间隔：与"窗口内次数"是两件事（见 CallCooldown 类注释）
        String cooldownToken = null;
        if (hasText(command.phone()) && callCooldown != null) {
            CallCooldown cooldown = callCooldown.getIfAvailable();
            if (cooldown != null && limits.phoneMinIntervalMinutes() > 0) {
                CooldownReservation reservation = cooldown.reserveWithToken(
                        command.tenantId(), command.phone().trim(), limits.phoneMinInterval());
                if (reservation.allowed()) {
                    cooldownToken = reservation.token();
                } else {
                    exceeded = true;
                }
            }
        }
        return new FrequencyCheck(exceeded, cooldownToken);
    }

    /**
     * 单维度判定：自然日 N 次 + 每 M 小时 K 次；存储降级时按配置决定是否拦截
     */
    private boolean exceeded(FrequencyLimiter limiter, PrecheckCommand command, PrecheckLimits limits,
                             String dimension,
                             String subject, ZonedDateTime now, int dailyLimit, int windowHours,
                             int windowLimit) {
        List<FrequencyRule> rules = List.of(
                FrequencyWindows.daily(dimension + "-daily", dailyLimit, now.toLocalDate(), limits.zone()),
                FrequencyWindows.block(dimension + "-" + windowHours + "h", windowLimit, now,
                        Duration.ofHours(windowHours)));
        FrequencyDecision decision = limiter.check(command.tenantId(), subject, rules);
        if (!decision.allowed()) {
            return true;
        }
        return decision.degraded() && limits.failClosedOnError();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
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
