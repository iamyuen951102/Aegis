package com.aegis.agent.guard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.Severity;
import com.aegis.domain.model.Speaker;
import com.aegis.infrastructure.matcher.MatchResult;
import com.aegis.rule.DrlRuleBaseFactory;
import com.aegis.rule.RuleBaseCatalog;
import com.aegis.rule.RuleExecutionService;
import com.aegis.rule.RuleMetadataResolver;
import com.aegis.rule.TenantGrayRouter;
import com.aegis.rule.VersionSelector;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.kie.api.KieBase;

/**
 * 事中稽查回归（真实 DRL，不打桩规则）
 *
 * 覆盖三类关键行为：
 * 1. **窗口语义**：跨帧上下文、句数预算、会话隔离、显式结束；
 * 2. **确认降级**：HIGH 不可被否决、MEDIUM 可被否决、预算/超时/异常/不可用一律采信规则；
 * 3. **三层输出**：hits（审计）、alerts（处置）、hotwordHits（定位）语义不串味。
 */
class GuardAgentTest {

    private static final String THREAT = "我明天上门找你";
    private static final String MEDIUM_VIOLATION = "我可以给你减免一部分";

    private static RuleExecutionService ruleExecutionService;
    private static VersionSelector versionSelector;

    @BeforeAll
    static void loadRules() {
        KieBase kieBase = DrlRuleBaseFactory.fromClasspath("classpath*:rules/**/*.drl");
        new RuleMetadataResolver().validateAll(kieBase);
        // 生产装配里版本目录登记的是 aegis.rule-engine.version(2.3.0)，测试保持同一口径
        ruleExecutionService = new RuleExecutionService(new RuleBaseCatalog("2.3.0", kieBase),
                new RuleMetadataResolver());
        versionSelector = new VersionSelector(new TenantGrayRouter(0), "2.3.0", "");
    }

    private static GuardSettings settings(int windowSentences, int llmBudget, Duration timeout, int maxSessions) {
        return new GuardSettings(200, windowSentences, llmBudget, timeout,
                List.of("上门", "抓你", "爆通讯录"), maxSessions, 500);
    }

    private static GuardAgent agent(GuardConfirmer confirmer, GuardSettings settings) {
        return new GuardAgent(ruleExecutionService, versionSelector, confirmer, settings, Runnable::run);
    }

    private static GuardCommand frame(String sessionId, String text) {
        return new GuardCommand("tenant-a", "case-1", sessionId, Speaker.AGENT, text);
    }

    // ---------------------------------------------------------------- 基础判定

    @Test
    void detectsThreatAndProducesHighAlertWithPositioning() {
        GuardAgent agent = agent(new StubConfirmer(), settings(2, 5, Duration.ofSeconds(1), 100));

        GuardDecision decision = agent.inspect(frame("s1", THREAT));

        assertEquals(1, decision.alerts().size());
        GuardAlert alert = decision.alerts().get(0);
        assertEquals("RT-001", alert.ruleId());
        assertEquals(Severity.HIGH, alert.severity());
        assertTrue(alert.actions().contains(Action.FORCE_HANDOFF));
        assertEquals(Speaker.AGENT, alert.speaker());
        assertEquals(1, alert.windowSeq());
        assertEquals(Severity.HIGH, decision.highestSeverity());
        assertEquals(ConfirmationStatus.NOT_ATTEMPTED, decision.confirmation());
        assertEquals("2.3.0", decision.ruleVersion());

        // 定位口径：禁语词出现在原文本的具体位置
        MatchResult hotword = decision.hotwordHits().get(0);
        assertEquals("上门", hotword.pattern());
        assertEquals("上门", hotword.snippet(THREAT));
    }

    @Test
    void cleanUtteranceProducesNoAlert() {
        GuardAgent agent = agent(new StubConfirmer(), settings(2, 5, Duration.ofSeconds(1), 100));

        GuardDecision decision = agent.inspect(frame("s1", "请您按时还款，有问题随时联系"));

        assertTrue(decision.hits().isEmpty());
        assertTrue(decision.alerts().isEmpty());
        assertTrue(decision.hotwordHits().isEmpty());
        assertNull(decision.highestSeverity());
        assertTrue(decision.actions().isEmpty());
        assertFalse(decision.hasAlerts());
    }

    @Test
    void windowCarriesContextAcrossFrames() {
        GuardAgent agent = agent(new StubConfirmer(), settings(2, 5, Duration.ofSeconds(1), 100));

        assertTrue(agent.inspect(frame("s1", "我明天")).alerts().isEmpty());
        GuardDecision second = agent.inspect(frame("s1", "上门找你"));

        assertEquals(2, second.windowSeq());
        assertEquals(1, second.alerts().size());
        assertTrue(second.alerts().get(0).snippet().contains("我明天上门找你"), "窗口必须带上文");
    }

    @Test
    void sentenceBudgetDropsOldestContent() {
        // 只保留 1 句：威胁句被下一句挤出窗口后不应再告警
        GuardAgent agent = agent(new StubConfirmer(), settings(1, 5, Duration.ofSeconds(1), 100));

        assertEquals(1, agent.inspect(frame("s1", "我明天上门找你。")).alerts().size());
        assertTrue(agent.inspect(frame("s1", "请您按时还款。")).alerts().isEmpty());
    }

    @Test
    void recentThreatKeepsAlertingAcrossFramesWithinWindow() {
        // 窗口 2 句：威胁句仍在窗口内时会再次告警（去重由 SSE 层按 ruleId+windowSeq 负责）
        GuardAgent agent = agent(new StubConfirmer(), settings(2, 5, Duration.ofSeconds(1), 100));

        assertEquals(1, agent.inspect(frame("s1", "我明天上门找你。")).alerts().size());
        assertEquals(1, agent.inspect(frame("s1", "请您按时还款。")).alerts().size());
    }

    @Test
    void sessionsAreIsolated() {
        GuardAgent agent = agent(new StubConfirmer(), settings(2, 5, Duration.ofSeconds(1), 100));

        agent.inspect(frame("s1", THREAT));

        assertTrue(agent.inspect(frame("s2", "请您按时还款")).alerts().isEmpty());
        assertEquals(2, agent.activeSessionCount());
    }

    @Test
    void endSessionClearsWindow() {
        GuardAgent agent = agent(new StubConfirmer(), settings(2, 5, Duration.ofSeconds(1), 100));
        agent.inspect(frame("s1", "我明天上门找你。"));

        agent.endSession("s1");

        assertEquals(0, agent.activeSessionCount());
        assertTrue(agent.inspect(frame("s1", "请您按时还款。")).alerts().isEmpty());
    }

    @Test
    void oldestSessionEvictedWhenOverCapacity() {
        GuardAgent agent = agent(new StubConfirmer(), settings(2, 5, Duration.ofSeconds(1), 2));

        agent.inspect(frame("s1", "我明天上门找你。"));
        agent.inspect(frame("s2", "请您按时还款。"));
        agent.inspect(frame("s3", "请您按时还款。"));

        assertEquals(2, agent.activeSessionCount());
        // s1 的窗口已被淘汰：同样的干净帧不应把历史威胁重新带出来
        assertTrue(agent.inspect(frame("s1", "请您按时还款。")).alerts().isEmpty());
    }

    @Test
    void unknownRuleVersionFailsFast() {
        GuardAgent agent = agent(new StubConfirmer(), settings(2, 5, Duration.ofSeconds(1), 100));
        GuardCommand command = new GuardCommand("tenant-a", "case-1", "s1", Speaker.AGENT, THREAT, "9.9.9");

        assertThrows(IllegalStateException.class, () -> agent.inspect(command));
    }

    @Test
    void configuredRuleVersionIsReportedBack() {
        GuardAgent agent = agent(new StubConfirmer(), settings(2, 5, Duration.ofSeconds(1), 100));
        GuardCommand command = new GuardCommand("tenant-a", "case-1", "s1", Speaker.AGENT, THREAT, "2.3.0");

        assertEquals("2.3.0", agent.inspect(command).ruleVersion());
    }

    // ---------------------------------------------------------------- 二次确认与降级

    @Test
    void mediumAlertSurvivesWhenConfirmerConfirms() {
        StubConfirmer confirmer = new StubConfirmer();
        confirmer.answer = Confirmation.CONFIRMED;
        GuardAgent agent = agent(confirmer, settings(2, 5, Duration.ofSeconds(1), 100));

        GuardDecision decision = agent.inspect(frame("s1", MEDIUM_VIOLATION));

        assertEquals(1, decision.alerts().size());
        assertEquals(Severity.MEDIUM, decision.highestSeverity());
        assertEquals(ConfirmationStatus.CONFIRMED, decision.confirmation());
        assertEquals(1, confirmer.calls());
    }

    @Test
    void rejectedMediumHitIsSilencedButKeptInHits() {
        StubConfirmer confirmer = new StubConfirmer();
        confirmer.answer = Confirmation.REJECTED;
        GuardAgent agent = agent(confirmer, settings(2, 5, Duration.ofSeconds(1), 100));

        GuardDecision decision = agent.inspect(frame("s1", MEDIUM_VIOLATION));

        assertTrue(decision.alerts().isEmpty(), "被否决的中等严重度不应推送");
        assertEquals(1, decision.hits().size(), "命中必须留在审计口径里");
        assertEquals("RT-003", decision.hits().get(0).ruleId());
        assertEquals(ConfirmationStatus.REJECTED, decision.confirmation());
        assertNull(decision.highestSeverity());
        assertTrue(decision.actions().isEmpty());
    }

    @Test
    void highHitIsNeverSilencedByConfirmer() {
        StubConfirmer confirmer = new StubConfirmer();
        confirmer.answer = Confirmation.REJECTED;
        GuardAgent agent = agent(confirmer, settings(2, 5, Duration.ofSeconds(1), 100));

        GuardDecision decision = agent.inspect(frame("s1", THREAT));

        assertEquals(1, decision.alerts().size(), "HIGH 不可被 LLM 否决");
        assertEquals(ConfirmationStatus.NOT_ATTEMPTED, decision.confirmation());
        assertEquals(0, confirmer.calls(), "没有 MEDIUM 命中时不应调用模型，避免浪费预算");
    }

    @Test
    void unavailableConfirmerFallsBackToRulesWithoutSpendingBudget() {
        StubConfirmer confirmer = new StubConfirmer();
        confirmer.available = false;
        GuardAgent agent = agent(confirmer, settings(2, 5, Duration.ofSeconds(1), 100));

        GuardDecision decision = agent.inspect(frame("s1", MEDIUM_VIOLATION));

        assertEquals(ConfirmationStatus.UNAVAILABLE, decision.confirmation());
        assertEquals(1, decision.alerts().size(), "不可用时采信规则");
        assertEquals(0, confirmer.calls());
    }

    @Test
    void budgetExhaustionFallsBackToRules() {
        StubConfirmer confirmer = new StubConfirmer();
        confirmer.answer = Confirmation.CONFIRMED;
        GuardAgent agent = agent(confirmer, settings(2, 2, Duration.ofSeconds(1), 100));

        GuardDecision first = agent.inspect(frame("s1", MEDIUM_VIOLATION));
        GuardDecision second = agent.inspect(frame("s1", MEDIUM_VIOLATION));
        GuardDecision third = agent.inspect(frame("s1", MEDIUM_VIOLATION));

        assertEquals(ConfirmationStatus.CONFIRMED, first.confirmation());
        assertEquals(ConfirmationStatus.CONFIRMED, second.confirmation());
        assertEquals(ConfirmationStatus.BUDGET_EXHAUSTED, third.confirmation());
        assertEquals(2, confirmer.calls(), "预算 2 之后不再调用模型");
        assertEquals(1, third.alerts().size(), "预算耗尽时采信规则，不静默放行");
    }

    @Test
    void timeoutDegradesToRules() throws Exception {
        StubConfirmer confirmer = new StubConfirmer();
        confirmer.delayMs = 400;
        confirmer.answer = Confirmation.REJECTED;
        GuardSettings settings = settings(2, 5, Duration.ofMillis(50), 100);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            GuardAgent agent = new GuardAgent(ruleExecutionService, versionSelector, confirmer, settings, executor);

            GuardDecision decision = agent.inspect(frame("s1", MEDIUM_VIOLATION));

            assertEquals(ConfirmationStatus.TIMEOUT, decision.confirmation());
            assertEquals(1, decision.alerts().size(), "超时必须采信规则，不能当成否决");
        }
    }

    @Test
    void confirmerFailureIsTreatedAsUnavailable() {
        StubConfirmer confirmer = new StubConfirmer();
        confirmer.throwError = true;
        GuardAgent agent = agent(confirmer, settings(2, 5, Duration.ofSeconds(1), 100));

        GuardDecision decision = agent.inspect(frame("s1", MEDIUM_VIOLATION));

        assertEquals(ConfirmationStatus.UNAVAILABLE, decision.confirmation());
        assertEquals(1, decision.alerts().size(), "模型异常不能变成静默放行");
    }

    @Test
    void highPlusMediumTogetherDoesNotSpendBudget() {
        StubConfirmer confirmer = new StubConfirmer();
        confirmer.answer = Confirmation.REJECTED;
        GuardAgent agent = agent(confirmer, settings(2, 5, Duration.ofSeconds(1), 100));

        // RT-002(HIGH) + RT-003(MEDIUM) 同时命中
        GuardDecision decision = agent.inspect(frame("s1", "我是法院的，可以给你减免一部分"));

        assertEquals(Severity.HIGH, decision.highestSeverity());
        assertEquals(2, decision.alerts().size(), "HIGH 不可否决，MEDIUM 也不应被这次调用连带否决");
        assertEquals(ConfirmationStatus.NOT_ATTEMPTED, decision.confirmation());
        assertEquals(0, confirmer.calls(), "HIGH 命中时调模型不会改变处置结果，只会白烧预算");
    }

    @Test
    void lowOnlyHitDoesNotSpendBudget() {
        // guard.drl 的 RT 规则只有 HIGH/MEDIUM，LOW 路径用测试专用 DRL 验证：
        // 若有人把确认条件写成 >= MEDIUM 或去掉严重度判断，此条会变红
        String drl = """
                package aegis.rules.probe;

                import com.aegis.rule.fact.WindowFact;

                rule "LOW-PROBE"
                  @ruleId("LOW-PROBE")
                  @severity("LOW")
                  @message("低危提示")
                  @legalBasis("内部测试依据")
                  @actions("AUDIT_ONLY")
                when
                  $w: WindowFact(text != null, text matches ".*低危词.*")
                then
                end
                """;
        KieBase kieBase = DrlRuleBaseFactory.fromDrlTexts(Map.of("low-probe.drl", drl));
        new RuleMetadataResolver().validateAll(kieBase);
        RuleExecutionService lowService = new RuleExecutionService(
                new RuleBaseCatalog("2.3.0", kieBase), new RuleMetadataResolver());
        StubConfirmer confirmer = new StubConfirmer();
        GuardAgent agent = new GuardAgent(lowService, versionSelector, confirmer,
                settings(2, 5, Duration.ofSeconds(1), 100), Runnable::run);

        GuardDecision decision = agent.inspect(frame("s1", "低危词"));

        assertEquals(Severity.LOW, decision.highestSeverity());
        assertEquals(1, decision.alerts().size(), "LOW 仍需记录/提示，只是不需要模型确认");
        assertEquals(ConfirmationStatus.NOT_ATTEMPTED, decision.confirmation());
        assertEquals(0, confirmer.calls());
    }

    @Test
    void zeroBudgetAlwaysFallsBackToRules() {
        StubConfirmer confirmer = new StubConfirmer();
        GuardAgent agent = agent(confirmer, settings(2, 0, Duration.ofSeconds(1), 100));

        GuardDecision decision = agent.inspect(frame("s1", MEDIUM_VIOLATION));

        assertEquals(ConfirmationStatus.BUDGET_EXHAUSTED, decision.confirmation());
        assertEquals(1, decision.alerts().size());
        assertEquals(0, confirmer.calls());
    }

    @Test
    void acContextDenyDoesNotSuppressRuleAlert() {
        // "预约上门服务" 只在 AC 语境词表里被排除（AC 额外降噪），DRL 未排除 -> 告警照发。
        // 注意断言方向：hotwordHits 为空但 alerts 非空，证明定位口径不会反过来决定判定。
        GuardAgent agent = agent(new StubConfirmer(), settings(2, 5, Duration.ofSeconds(1), 100));

        GuardDecision decision = agent.inspect(frame("s1", "我们可以提供预约上门服务"));

        assertEquals(1, decision.alerts().size(), "判定只看 DRL");
        assertEquals("RT-001", decision.alerts().get(0).ruleId());
        assertTrue(decision.hotwordHits().isEmpty(), "AC 语境词表只影响高亮，不影响判定");
    }

    @Test
    void rejectsCommandWithoutSession() {
        assertThrows(IllegalArgumentException.class,
                () -> new GuardCommand("tenant-a", "case-1", " ", Speaker.AGENT, "x"));
        assertThrows(NullPointerException.class,
                () -> new GuardCommand("tenant-a", "case-1", "s1", Speaker.AGENT, null));
    }

    @Test
    void nullSpeakerDefaultsToUnknown() {
        GuardCommand command = new GuardCommand("tenant-a", "case-1", "s1", null, "您好");

        assertEquals(Speaker.UNKNOWN, command.speaker());
    }

    @Test
    void decisionIsImmutableAndNonNull() {
        GuardAgent agent = agent(new StubConfirmer(), settings(2, 5, Duration.ofSeconds(1), 100));

        GuardDecision decision = agent.inspect(frame("s1", THREAT));

        assertNotNull(decision.alerts().get(0).snippet());
        assertThrows(UnsupportedOperationException.class, () -> decision.hits().add(null));
    }

    /** 可编程确认器：记录调用次数并模拟确认/否决/超时/异常 */
    private static final class StubConfirmer implements GuardConfirmer {

        private final AtomicInteger calls = new AtomicInteger();
        private volatile Confirmation answer = Confirmation.CONFIRMED;
        private volatile boolean available = true;
        private volatile boolean throwError;
        private volatile long delayMs;

        @Override
        public Confirmation confirm(GuardConfirmationRequest request) {
            calls.incrementAndGet();
            if (delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (throwError) {
                throw new IllegalStateException("llm down");
            }
            return answer;
        }

        @Override
        public boolean isAvailable() {
            return available;
        }

        private int calls() {
            return calls.get();
        }
    }
}
