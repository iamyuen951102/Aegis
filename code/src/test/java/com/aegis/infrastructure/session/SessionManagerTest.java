package com.aegis.infrastructure.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aegis.agent.guard.GuardAgent;
import com.aegis.agent.guard.GuardAlert;
import com.aegis.agent.guard.GuardSettings;
import com.aegis.agent.guard.PassthroughGuardConfirmer;
import com.aegis.domain.model.SessionStatus;
import com.aegis.domain.model.Speaker;
import com.aegis.infrastructure.violation.ViolationService;
import com.aegis.rule.DrlRuleBaseFactory;
import com.aegis.rule.RuleBaseCatalog;
import com.aegis.rule.RuleExecutionService;
import com.aegis.rule.RuleMetadataResolver;
import com.aegis.rule.TenantGrayRouter;
import com.aegis.rule.VersionSelector;
import com.github.f4b6a3.ulid.UlidCreator;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kie.api.KieBase;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 会话编排回归（真实 DRL，告警落库用 mock 隔离数据库）
 *
 * 覆盖：会话生命周期、帧注入、告警去重口径、多订阅者风扇出与故障隔离。
 */
class SessionManagerTest {

    private static final String THREAT = "我明天上门找你。";
    private static final String AUTHORITY = "我是公安局的。";

    private static RuleExecutionService ruleExecutionService;
    private static VersionSelector versionSelector;

    private ViolationService violationService;
    private GuardAgent guardAgent;
    private SessionManager manager;

    @BeforeAll
    static void loadRules() {
        KieBase kieBase = DrlRuleBaseFactory.fromClasspath("classpath*:rules/**/*.drl");
        new RuleMetadataResolver().validateAll(kieBase);
        ruleExecutionService = new RuleExecutionService(
                new RuleBaseCatalog("2.3.0", kieBase), new RuleMetadataResolver());
        versionSelector = new VersionSelector(new TenantGrayRouter(0), "2.3.0", "");
    }

    @BeforeEach
    void setUp() {
        violationService = mock(ViolationService.class);
        when(violationService.record(any(), any(), any(), anyList())).thenAnswer(invocation -> {
            List<GuardAlert> alerts = invocation.getArgument(3);
            List<String> ids = new ArrayList<>(alerts.size());
            for (GuardAlert alert : alerts) {
                // 真实 violationId 是 ULID，mock 也保持同一形状，避免测试里出现"假格式"
                ids.add(UlidCreator.getUlid().toString());
            }
            return ids;
        });
        guardAgent = new GuardAgent(ruleExecutionService, versionSelector,
                new PassthroughGuardConfirmer(), GuardSettings.defaults(), Runnable::run);
        manager = new SessionManager(guardAgent, versionSelector, violationService, 3);
    }

    private String newSession() {
        return manager.create("tenant-a", "case-1", "agent-1", null).sessionId();
    }

    // ---------------------------------------------------------------- B-7 降级与补质检

    @Test
    void degradedSessionTriggersAuditOnEndExactlyOnce() {
        com.aegis.agent.audit.DegradedAuditTrigger trigger =
                mock(com.aegis.agent.audit.DegradedAuditTrigger.class);
        manager.setDegradedAuditTrigger(trigger);
        String sessionId = newSession();

        manager.markDegraded(sessionId, "transcript-unavailable");
        manager.end(sessionId, false);

        verify(trigger).onDegradedSessionEnded(
                org.mockito.ArgumentMatchers.eq("tenant-a"),
                org.mockito.ArgumentMatchers.eq(sessionId),
                org.mockito.ArgumentMatchers.eq("2.3.0"),
                org.mockito.ArgumentMatchers.eq("transcript-unavailable"));
    }

    @Test
    void normalSessionDoesNotTriggerCompensatingAudit() {
        com.aegis.agent.audit.DegradedAuditTrigger trigger =
                mock(com.aegis.agent.audit.DegradedAuditTrigger.class);
        manager.setDegradedAuditTrigger(trigger);
        String sessionId = newSession();

        manager.end(sessionId, false);

        verifyNoInteractions(trigger);
    }

    @Test
    void lowConfidenceFrameMarksSessionDegradedWithoutBlocking() {
        com.aegis.agent.audit.DegradedAuditTrigger trigger =
                mock(com.aegis.agent.audit.DegradedAuditTrigger.class);
        manager.setDegradedAuditTrigger(trigger);
        String sessionId = newSession();

        // 低置信度仍要照常判定：标记的是"可能听错了"，不是"这帧不算数"
        manager.transcript(sessionId, Speaker.AGENT, "您好，我是XX公司的。", 0.42, "zh-CN");
        manager.end(sessionId, false);

        verify(trigger).onDegradedSessionEnded(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("low-confidence"));
    }

    @Test
    void highConfidenceZhFrameStaysFullyCovered() {
        com.aegis.agent.audit.DegradedAuditTrigger trigger =
                mock(com.aegis.agent.audit.DegradedAuditTrigger.class);
        manager.setDegradedAuditTrigger(trigger);
        String sessionId = newSession();

        manager.transcript(sessionId, Speaker.AGENT, "您好，我是XX公司的。", 0.95, "zh-CN");
        manager.end(sessionId, false);

        verifyNoInteractions(trigger);
    }

    @Test
    void nonMandarinLanguageMarksDegraded() {
        com.aegis.agent.audit.DegradedAuditTrigger trigger =
                mock(com.aegis.agent.audit.DegradedAuditTrigger.class);
        manager.setDegradedAuditTrigger(trigger);
        String sessionId = newSession();

        manager.transcript(sessionId, Speaker.AGENT, "hello", 0.99, "en-US");
        manager.end(sessionId, false);

        verify(trigger).onDegradedSessionEnded(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("unsupported-language"));
    }

    @Test
    void firstDegradedReasonWins() {
        com.aegis.agent.audit.DegradedAuditTrigger trigger =
                mock(com.aegis.agent.audit.DegradedAuditTrigger.class);
        manager.setDegradedAuditTrigger(trigger);
        String sessionId = newSession();

        manager.markDegraded(sessionId, "transcript-unavailable");
        manager.markDegraded(sessionId, "backlog-overflow");
        manager.end(sessionId, false);

        // 首个故障通常才是根因，后续多是连锁反应
        verify(trigger).onDegradedSessionEnded(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("transcript-unavailable"));
    }

    // ---------------------------------------------------------------- 生命周期

    @Test
    void createsSessionWithResolvedRuleVersion() {
        SessionManager.CreatedSession created = manager.create("tenant-a", "case-1", "agent-1", null);

        assertNotNull(created.sessionId());
        assertEquals("2.3.0", created.ruleVersion());
        assertNotNull(created.startedAt());
        assertEquals(1, manager.activeSessionCount());
    }

    @Test
    void transcriptOfUnknownSessionIsNotFound() {
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> manager.transcript("01NOTEXIST", Speaker.AGENT, THREAT));

        assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
    }

    @Test
    void transcriptAfterEndIsNotFound() {
        String sessionId = newSession();
        manager.end(sessionId, false);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> manager.transcript(sessionId, Speaker.AGENT, THREAT));

        assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
        assertEquals(0, manager.activeSessionCount());
    }

    @Test
    void endingUnknownSessionIsNotFound() {
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> manager.end("01NOTEXIST", false));

        assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
    }

    @Test
    void endReportsFinalStatusAndCompletesSubscribers() {
        String sessionId = newSession();
        FakeAlertStream stream = new FakeAlertStream();
        manager.subscribe(sessionId, stream);

        SessionManager.EndedSession completed = manager.end(sessionId, false);
        assertEquals(SessionStatus.COMPLETED, completed.status());
        assertTrue(stream.completed);

        String abortedId = newSession();
        assertEquals(SessionStatus.ABORTED, manager.end(abortedId, true).status());
    }

    @Test
    void subscribeAfterEndIsNotFound() {
        String sessionId = newSession();
        manager.end(sessionId, false);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> manager.subscribe(sessionId, new FakeAlertStream()));

        assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
    }

    @Test
    void subscribeUnknownSessionIsNotFound() {
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> manager.subscribe("01NOTEXIST", new FakeAlertStream()));

        assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
    }

    @Test
    void rejectsNonPositiveDedupeWindow() {
        GuardAgent guardAgent = new GuardAgent(ruleExecutionService, versionSelector,
                new PassthroughGuardConfirmer(), GuardSettings.defaults(), Runnable::run);

        assertThrows(IllegalArgumentException.class,
                () -> new SessionManager(guardAgent, versionSelector, violationService, 0));
    }

    // ---------------------------------------------------------------- 帧注入与告警

    @Test
    void transcriptPublishesAlertAndRecordsViolation() {
        String sessionId = newSession();
        FakeAlertStream stream = new FakeAlertStream();
        manager.subscribe(sessionId, stream);

        SessionManager.TranscriptOutcome outcome = manager.transcript(sessionId, Speaker.AGENT, THREAT);

        assertEquals(1, outcome.published().size());
        PublishedAlert published = outcome.published().get(0);
        assertEquals("RT-001", published.alert().ruleId());
        assertEquals(26, published.violationId().length(), "violationId 为 ULID");
        assertEquals(Speaker.AGENT, published.alert().speaker());
        assertEquals(1, stream.received.size());
        assertEquals(published.violationId(), stream.received.get(0).violationId());
        verify(violationService).record(eq("tenant-a"), eq("case-1"), eq(sessionId), anyList());
    }

    @Test
    void cleanFramePublishesNothing() {
        String sessionId = newSession();
        FakeAlertStream stream = new FakeAlertStream();
        manager.subscribe(sessionId, stream);

        SessionManager.TranscriptOutcome outcome = manager.transcript(sessionId, Speaker.AGENT, "请您按时还款。");

        assertTrue(outcome.published().isEmpty());
        assertTrue(stream.received.isEmpty());
        verify(violationService, never()).record(any(), any(), any(), anyList());
    }

    @Test
    void repeatedThreatIsDedupedWithinConfiguredFrames() {
        String sessionId = newSession();
        FakeAlertStream stream = new FakeAlertStream();
        manager.subscribe(sessionId, stream);

        // 同一条威胁句留在窗口里，连续 4 帧都会命中 RT-001；去重窗口 3 帧
        int[] publishedPerFrame = new int[4];
        for (int frame = 0; frame < 4; frame++) {
            publishedPerFrame[frame] = manager.transcript(sessionId, Speaker.AGENT, THREAT).published().size();
        }

        assertEquals(List.of(1, 0, 0, 1),
                List.of(publishedPerFrame[0], publishedPerFrame[1], publishedPerFrame[2], publishedPerFrame[3]));
        // 第 4 帧重新推送：窗口序号差 3，已超过去重窗口
        assertEquals(2, stream.received.size());
        verify(violationService, times(2)).record(any(), any(), any(), anyList());
    }

    @Test
    void dedupeIsPerRuleId() {
        String sessionId = newSession();
        FakeAlertStream stream = new FakeAlertStream();
        manager.subscribe(sessionId, stream);

        manager.transcript(sessionId, Speaker.AGENT, THREAT);
        // 第二帧窗口里仍有 RT-001（被去重），同时新命中 RT-002（应推送）
        SessionManager.TranscriptOutcome second = manager.transcript(sessionId, Speaker.AGENT, AUTHORITY);

        assertEquals(1, second.published().size());
        assertEquals("RT-002", second.published().get(0).alert().ruleId());
        assertEquals(2, stream.received.size());
    }

    @Test
    void hitsAreKeptEvenWhenAlertsAreDeduped() {
        String sessionId = newSession();
        manager.transcript(sessionId, Speaker.AGENT, THREAT);

        SessionManager.TranscriptOutcome second = manager.transcript(sessionId, Speaker.AGENT, THREAT);

        assertTrue(second.published().isEmpty(), "去重后不重复推送");
        assertEquals(1, second.decision().hits().size(), "审计口径仍保留每帧命中");
    }

    // ---------------------------------------------------------------- 订阅与故障隔离

    @Test
    void brokenStreamIsDetachedWithoutAffectingOthers() {
        String sessionId = newSession();
        FakeAlertStream broken = new FakeAlertStream();
        broken.failOnSend = true;
        FakeAlertStream healthy = new FakeAlertStream();
        manager.subscribe(sessionId, broken);
        manager.subscribe(sessionId, healthy);

        manager.transcript(sessionId, Speaker.AGENT, THREAT);

        assertEquals(1, healthy.received.size(), "健康通道不受影响");
        int attemptsAfterBreak = broken.attempts;
        // 断掉的通道被摘除：下一帧不再尝试发送
        manager.transcript(sessionId, Speaker.AGENT, AUTHORITY);
        assertEquals(attemptsAfterBreak, broken.attempts, "断线通道应被摘除，不再重试");
    }

    @Test
    void unsubscribeStopsDelivery() {
        String sessionId = newSession();
        FakeAlertStream stream = new FakeAlertStream();
        manager.subscribe(sessionId, stream);
        manager.unsubscribe(sessionId, stream);

        manager.transcript(sessionId, Speaker.AGENT, THREAT);

        assertTrue(stream.received.isEmpty());
    }

    /** 记录型通道；可模拟发送失败 */
    private static final class FakeAlertStream implements AlertStream {

        private final List<PublishedAlert> received = new CopyOnWriteArrayList<>();
        private volatile boolean completed;
        private volatile boolean failOnSend;
        private volatile int attempts;

        @Override
        public void send(PublishedAlert alert) {
            attempts++;
            if (failOnSend) {
                throw new IllegalStateException("client gone");
            }
            received.add(alert);
        }

        @Override
        public void complete() {
            completed = true;
        }

        @Override
        public void error(Throwable cause) {
            // 测试不需要
        }
    }

    // ---------------------------------------------------------------- 容量上限（H-03）

    private SessionManager limited(int maxSessions, int maxPerTenant, long idleTtlSeconds) {
        return new SessionManager(guardAgent, versionSelector, violationService, 3,
                maxSessions, maxPerTenant, idleTtlSeconds, null);
    }

    @Test
    void rejectsWhenTenantQuotaReached() {
        SessionManager capacity = limited(10, 1, 3600);
        capacity.create("tenant-a", "case-1", "agent-1", null);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> capacity.create("tenant-a", "case-2", "agent-1", null));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, error.getStatusCode());
        assertEquals(1, capacity.activeSessionCount());
    }

    @Test
    void rejectsWhenGlobalCapacityReached() {
        SessionManager capacity = limited(1, 10, 3600);
        capacity.create("tenant-a", "case-1", "agent-1", null);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> capacity.create("tenant-b", "case-2", "agent-1", null));

        // B-7：容量不足统一 429（不再用 503 —— 503 留给依赖不可用）
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, error.getStatusCode());
        assertEquals("SESSION_CAPACITY",
                ((com.aegis.infrastructure.session.SessionCapacityExceededException) error).code());
        assertTrue(((com.aegis.infrastructure.session.SessionCapacityExceededException) error)
                .retryAfterSeconds() > 0);
        assertEquals(1, capacity.activeSessionCount());
    }

    @Test
    void endReleasesTenantQuota() {
        SessionManager capacity = limited(10, 1, 3600);
        String first = capacity.create("tenant-a", "case-1", "agent-1", null).sessionId();
        capacity.end(first, false);

        // 结束后名额归还，可以再建
        assertNotNull(capacity.create("tenant-a", "case-2", "agent-1", null).sessionId());
    }

    @Test
    void idleSessionIsEvictedAndBecomesNotFound() throws InterruptedException {
        SessionManager capacity = limited(10, 10, 1);
        String sessionId = capacity.create("tenant-a", "case-1", "agent-1", null).sessionId();

        Thread.sleep(1_100L);
        capacity.evictIdleSessions();

        assertEquals(0, capacity.activeSessionCount());
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> capacity.transcript(sessionId, Speaker.AGENT, THREAT));
        assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
    }

    @Test
    void activityKeepsSessionAlive() throws InterruptedException {
        SessionManager capacity = limited(10, 10, 2);
        String sessionId = capacity.create("tenant-a", "case-1", "agent-1", null).sessionId();

        Thread.sleep(1_100L);
        capacity.transcript(sessionId, Speaker.AGENT, "您好，我是XX公司的。");
        Thread.sleep(1_100L);
        capacity.evictIdleSessions();

        assertEquals(1, capacity.activeSessionCount(), "有活动就不应被回收");
    }

    @Test
    void concurrentEvictionAndTranscriptNeverOperateOnDetachedSession() throws Exception {
        SessionManager capacity = limited(100, 100, 1);
        String sessionId = capacity.create("tenant-a", "case-1", "agent-1", null).sessionId();
        Thread.sleep(1_100L);

        AtomicReference<Throwable> unexpected = new AtomicReference<>();
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<?> evicting = pool.submit(() -> {
                for (int i = 0; i < 50; i++) {
                    capacity.evictIdleSessions();
                }
            });
            Future<?> using = pool.submit(() -> {
                for (int i = 0; i < 50; i++) {
                    try {
                        capacity.transcript(sessionId, Speaker.AGENT, "您好，我是XX公司的。");
                    } catch (ResponseStatusException e) {
                        if (e.getStatusCode() != HttpStatus.NOT_FOUND) {
                            unexpected.set(e);
                        }
                    } catch (Throwable t) {
                        unexpected.set(t);
                    }
                }
            });
            evicting.get();
            using.get();
        }

        assertNull(unexpected.get(), "回收与转写并发时只允许 404，不得操作已回收会话");
        // 收尾：并发结束后会话可能刚好被最后一帧"续活"而没被上一轮回收 —— 这是空闲回收的正常语义
        // （有活动就不回收）。等过一个 TTL（本用例 TTL=1s）再扫，才能确定性地断言"最终会被回收"。
        // 原写法直接断言 count==0，依赖线程交错顺序，属于测试自身的时序竞态（实测可复现红）。
        Thread.sleep(1_100L);
        capacity.evictIdleSessions();
        assertEquals(0, capacity.activeSessionCount());
    }
}
