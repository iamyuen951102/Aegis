package com.aegis.agent.guard;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import com.aegis.infrastructure.matcher.AhoCorasickMatcher;
import com.aegis.infrastructure.metrics.AegisMetrics;
import com.aegis.infrastructure.matcher.MatchResult;
import com.aegis.infrastructure.window.SlidingWindowBuffer;
import com.aegis.infrastructure.window.WindowFrame;
import com.aegis.rule.RuleExecutionService;
import com.aegis.rule.VersionSelector;
import com.aegis.rule.fact.WindowFact;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * 事中稽查 Agent
 *
 * 处理链路（单帧 ≤ {@code max-latency-ms} 预算）：
 *
 * <pre>
 * 转写帧 -> 会话窗口追加 -> 窗口快照/句子/序号 -> WindowFact -> DRL 判定（唯一判定口径）
 *        -> 禁语词定位（AC 自动机，仅高亮） -> [有 MEDIUM 命中时] LLM 二次确认（预算 + 超时降级）
 *        -> 分级处置（actions 聚合） -> GuardDecision（hits / alerts / hotwordHits 三层）
 * </pre>
 *
 * 三条刻意的设计取舍：
 * 1. **DRL 是唯一判定口径**：AC 自动机不做判定，只给禁语位置。若用 AC 结果决定"要不要跑规则"，
 *    那些不依赖禁语词表的规则（RT-002 冒充公检法、RT-003 超权限承诺）会被静默跳过。
 * 2. **LLM 只能压制 MEDIUM**：HIGH 命中永不被否决（漏掉一次威胁表述的代价远高于多报）；
 *    超时/预算耗尽/不可用一律按"采信规则"处理，故障不允许变成静默放行。
 * 3. **命中不丢**：被否决的命中仍留在 {@link GuardDecision#hits()}，只有 alerts 变空，
 *    审计侧才能回答"为什么当时没告警"。
 *
 * 会话状态（窗口 + LLM 预算）由本类持有：会话结束时调用 {@link #endSession(String)}；
 * 超过 {@code max-sessions} 时按最久未用淘汰（兜底，正常回收靠显式 endSession）。
 *
 * 二次确认跑在 {@code guardConfirmationExecutor}（虚拟线程）上，因此 3 秒超时才能真正生效；
 * 若改成同步执行器，超时控制会退化为"等它跑完"。
 */
@Component
public class GuardAgent {

    private static final Logger log = LoggerFactory.getLogger(GuardAgent.class);

    private static final Comparator<GuardAlert> ALERT_ORDER =
            Comparator.comparingInt((GuardAlert alert) -> alert.severity().ordinal()).reversed()
                    .thenComparing(GuardAlert::ruleId);

    private final RuleExecutionService ruleExecutionService;
    private final VersionSelector versionSelector;
    private final GuardConfirmer confirmer;
    private final GuardSettings settings;
    private final Executor confirmationExecutor;
    private final AegisMetrics metrics;
    /** 禁语词表为空时不建自动机（AhoCorasickMatcher 不允许空模式集） */
    private final AhoCorasickMatcher hotwordMatcher;

    private final ConcurrentMap<String, SessionState> sessions = new ConcurrentHashMap<>();
    /** 淘汰串行化：突发新会话时只让一个线程做 O(n) 扫描，其余线程直接放行 */
    private final ReentrantLock evictionLock = new ReentrantLock();

    @Autowired
    public GuardAgent(
            RuleExecutionService ruleExecutionService,
            VersionSelector versionSelector,
            GuardConfirmer confirmer,
            GuardSettings settings,
            @Qualifier("guardConfirmationExecutor") Executor confirmationExecutor,
            AegisMetrics metrics) {
        this.ruleExecutionService = Objects.requireNonNull(ruleExecutionService, "ruleExecutionService cannot be null");
        this.versionSelector = Objects.requireNonNull(versionSelector, "versionSelector cannot be null");
        this.confirmer = Objects.requireNonNull(confirmer, "confirmer cannot be null");
        this.settings = Objects.requireNonNull(settings, "settings cannot be null");
        this.confirmationExecutor = Objects.requireNonNull(confirmationExecutor, "confirmationExecutor cannot be null");
        this.metrics = Objects.requireNonNull(metrics, "metrics cannot be null");
        this.hotwordMatcher = settings.hotwords().isEmpty()
                ? null
                : new AhoCorasickMatcher(settings.hotwords());
    }

    /**
     * 稽查一个转写帧
     *
     * 该方法不抛业务异常：窗口/规则/模型任何环节失败都不应中断通话。
     * 规则版本未知仍会抛 {@link IllegalStateException}（与事前闸门一致：不允许静默换口径）。
     */
    public GuardDecision inspect(GuardCommand command) {
        Objects.requireNonNull(command, "command cannot be null");
        long start = System.nanoTime();

        SessionState state = stateFor(command.sessionId());
        // 一次临界区内完成追加与读取：避免并发帧拿到"快照含新帧、序号还是旧帧"的杂交视图
        WindowFrame frame = state.buffer().appendAndSnapshot(command.text());

        String snapshot = frame.snapshot();
        long windowSeq = frame.appendSeq();
        String ruleVersion = versionSelector.selectTrusted(command.tenantId(), command.requestedRuleVersion());

        List<RuleHit> hits = ruleExecutionService.evaluate(ruleVersion,
                new WindowFact(command.sessionId(), snapshot, frame.sentences(), windowSeq));

        ConfirmationStatus confirmation = ConfirmationStatus.NOT_ATTEMPTED;
        List<RuleHit> alertingHits = hits;
        if (requiresConfirmation(hits)) {
            ConfirmationStatus status = confirm(state, command.sessionId(), snapshot, hits);
            confirmation = status;
            if (status == ConfirmationStatus.REJECTED) {
                alertingHits = hits.stream().filter(hit -> hit.severity() != Severity.MEDIUM).toList();
            }
        }

        List<GuardAlert> alerts = alertingHits.stream()
                .map(hit -> new GuardAlert(hit.ruleId(), hit.severity(), hit.message(), hit.legalBasis(),
                        hit.actions(), command.speaker(), windowSeq, snapshot))
                .sorted(ALERT_ORDER)
                .toList();

        long costMs = (System.nanoTime() - start) / 1_000_000L;
        metrics.guardFrame(System.nanoTime() - start, degraded(confirmation));
        for (GuardAlert alert : alerts) {
            metrics.guardAlert(alert.ruleId(), alert.severity().name());
        }
        if (costMs > settings.maxLatencyMs()) {
            log.warn("护栏稽查超出延迟预算：session={} costMs={} budget={}", command.sessionId(), costMs,
                    settings.maxLatencyMs());
        }

        return new GuardDecision(
                command.sessionId(),
                windowSeq,
                ruleVersion,
                hits,
                alerts,
                matchHotwords(snapshot),
                aggregateActions(alerts),
                alerts.isEmpty() ? null : alerts.get(0).severity(),
                confirmation,
                costMs);
    }

    /** 二次确认未能给出结论（超时/预算/不可用）即为降级：告警仍按规则发出 */
    private static boolean degraded(ConfirmationStatus status) {
        return status == ConfirmationStatus.TIMEOUT
                || status == ConfirmationStatus.BUDGET_EXHAUSTED
                || status == ConfirmationStatus.UNAVAILABLE;
    }

    /** 轻量装配（单测用）：不接指标注册表 */
    public GuardAgent(
            RuleExecutionService ruleExecutionService,
            VersionSelector versionSelector,
            GuardConfirmer confirmer,
            GuardSettings settings,
            Executor confirmationExecutor) {
        this(ruleExecutionService, versionSelector, confirmer, settings, confirmationExecutor, AegisMetrics.noop());
    }

    /** 会话结束：释放窗口与预算计数（未调用时由 max-sessions 兜底淘汰） */
    public void endSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        sessions.remove(sessionId.trim());
    }

    /** 当前持有窗口的会话数（测试与指标用） */
    public int activeSessionCount() {
        return sessions.size();
    }

    // ---------------------------------------------------------------- 二次确认

    /**
     * 是否需要 LLM 二次确认
     *
     * 只有"存在 MEDIUM 且不存在 HIGH/BLOCK"时才调用：HIGH/BLOCK 不可被否决，
     * 此时再调模型不会改变任何处置结果，只会白烧每会话仅 5 次的配额。
     */
    private static boolean requiresConfirmation(List<RuleHit> hits) {
        boolean hasMedium = false;
        for (RuleHit hit : hits) {
            if (hit.severity() == Severity.HIGH || hit.severity() == Severity.BLOCK) {
                return false;
            }
            if (hit.severity() == Severity.MEDIUM) {
                hasMedium = true;
            }
        }
        return hasMedium;
    }

    private ConfirmationStatus confirm(SessionState state, String sessionId, String snapshot, List<RuleHit> hits) {
        if (!confirmer.isAvailable()) {
            // 未配置 LLM：不调度、不消耗预算（否则每帧 MEDIUM 都会白白烧掉 5 次配额）
            return ConfirmationStatus.UNAVAILABLE;
        }
        if (!state.tryAcquireLlmCall(settings.llmBudgetPerSession())) {
            return ConfirmationStatus.BUDGET_EXHAUSTED;
        }
        GuardConfirmationRequest request = new GuardConfirmationRequest(sessionId, snapshot, hits);
        CompletableFuture<Confirmation> future =
                CompletableFuture.supplyAsync(() -> confirmer.confirm(request), confirmationExecutor);
        try {
            Confirmation result = future.get(settings.llmTimeout().toMillis(), TimeUnit.MILLISECONDS);
            if (result == null) {
                return ConfirmationStatus.UNAVAILABLE;
            }
            return switch (result) {
                case CONFIRMED -> ConfirmationStatus.CONFIRMED;
                case REJECTED -> ConfirmationStatus.REJECTED;
                case UNAVAILABLE -> ConfirmationStatus.UNAVAILABLE;
            };
        } catch (TimeoutException e) {
            future.cancel(true);
            log.warn("护栏 LLM 二次确认超时，按采信规则处理：session={} timeoutMs={}", sessionId,
                    settings.llmTimeout().toMillis());
            return ConfirmationStatus.TIMEOUT;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return ConfirmationStatus.TIMEOUT;
        } catch (ExecutionException e) {
            // 模型异常属于"不可用"，不是"判定为非违规"
            log.warn("护栏 LLM 二次确认失败，按采信规则处理：session={}", sessionId, e.getCause());
            return ConfirmationStatus.UNAVAILABLE;
        }
    }

    // ---------------------------------------------------------------- 定位与聚合

    private List<MatchResult> matchHotwords(String snapshot) {
        return hotwordMatcher == null ? List.of() : hotwordMatcher.match(snapshot);
    }

    private static List<Action> aggregateActions(List<GuardAlert> alerts) {
        LinkedHashSet<Action> actions = new LinkedHashSet<>();
        for (GuardAlert alert : alerts) {
            actions.addAll(alert.actions());
        }
        return List.copyOf(actions);
    }

    // ---------------------------------------------------------------- 会话状态

    private SessionState stateFor(String sessionId) {
        SessionState existing = sessions.get(sessionId);
        if (existing != null) {
            return existing;
        }
        SessionState created = new SessionState(new SlidingWindowBuffer(settings.windowChars(),
                settings.windowSentences()));
        SessionState raced = sessions.putIfAbsent(sessionId, created);
        if (raced != null) {
            return raced;
        }
        evictIfOverCapacity();
        return created;
    }

    private void evictIfOverCapacity() {
        if (sessions.size() <= settings.maxSessions()) {
            return;
        }
        if (!evictionLock.tryLock()) {
            // 已有线程在淘汰，它会把数量降下来；本帧不必再扫一遍 O(n)
            return;
        }
        try {
            while (sessions.size() > settings.maxSessions()) {
                String oldest = null;
                long oldestNanos = Long.MAX_VALUE;
                for (var entry : sessions.entrySet()) {
                    long lastUsed = entry.getValue().lastUsedNanos();
                    if (lastUsed < oldestNanos) {
                        oldestNanos = lastUsed;
                        oldest = entry.getKey();
                    }
                }
                if (oldest == null) {
                    return;
                }
                log.warn("护栏会话数超过上限 {}，淘汰最久未用会话 {}", settings.maxSessions(), oldest);
                sessions.remove(oldest);
            }
        } finally {
            evictionLock.unlock();
        }
    }

    /** 单会话状态：窗口 + LLM 预算 */
    private static final class SessionState {

        private final SlidingWindowBuffer buffer;
        private final AtomicInteger llmCalls = new AtomicInteger();
        private volatile long lastUsedNanos = System.nanoTime();

        private SessionState(SlidingWindowBuffer buffer) {
            this.buffer = buffer;
        }

        private SlidingWindowBuffer buffer() {
            lastUsedNanos = System.nanoTime();
            return buffer;
        }

        /** CAS 抢占一次预算；预算为 0 时恒返回 false */
        private boolean tryAcquireLlmCall(int budget) {
            while (true) {
                int used = llmCalls.get();
                if (used >= budget) {
                    return false;
                }
                if (llmCalls.compareAndSet(used, used + 1)) {
                    return true;
                }
            }
        }

        private long lastUsedNanos() {
            return lastUsedNanos;
        }
    }
}
