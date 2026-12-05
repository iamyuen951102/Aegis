package com.aegis.agent.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.rule.DrlRuleBaseFactory;
import com.aegis.rule.RuleBaseCatalog;
import com.aegis.rule.RuleExecutionService;
import com.aegis.rule.RuleMetadataResolver;
import com.aegis.rule.TenantGrayRouter;
import com.aegis.rule.VersionSelector;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.kie.api.KieBase;

/**
 * 事后质检回归（真实 DRL）
 *
 * 重点：判定口径来自 quality.drl、结果顺序稳定、失败与通过严格区分、
 * 批量并发（虚拟线程）不漏会话、重复执行幂等。
 */
class AuditServiceTest {

    private static final String MISSING_IDENTITY = "你欠的钱什么时候还";
    private static final String COMPLIANT = "我是XX公司的客服，请问您是张三先生吗";

    private static RuleExecutionService ruleExecutionService;
    private static VersionSelector versionSelector;

    @BeforeAll
    static void loadRules() {
        KieBase kieBase = DrlRuleBaseFactory.fromClasspath("classpath*:rules/**/*.drl");
        new RuleMetadataResolver().validateAll(kieBase);
        ruleExecutionService = new RuleExecutionService(
                new RuleBaseCatalog("2.3.0", kieBase), new RuleMetadataResolver());
        versionSelector = new VersionSelector(new TenantGrayRouter(0), "2.3.0", "");
    }

    /** 直接执行器：任务在提交线程内跑完，断言可确定 */
    private static AuditService synchronous(int maxSessions, int maxRetainedJobs) {
        return new AuditService(ruleExecutionService, versionSelector, Runnable::run, maxSessions, maxRetainedJobs);
    }

    private static AuditSessionInput compliant(String sessionId) {
        return new AuditSessionInput(sessionId, COMPLIANT, COMPLIANT, 60, "COMPLETED");
    }

    private static AuditSessionInput violating(String sessionId) {
        return new AuditSessionInput(sessionId, MISSING_IDENTITY, MISSING_IDENTITY, 20, "COMPLETED");
    }

    @Test
    void flagsMissingIdentityVerificationAndShortCall() {
        AuditService service = synchronous(500, 100);

        AuditJob job = service.submit(new AuditRequest("tenant-a", List.of(violating("s1"))));

        assertEquals(AuditJobState.COMPLETED, job.state());
        assertEquals(1, job.processed());
        assertEquals(0, job.failed());
        assertEquals(1, job.sessionsWithFindings());
        List<String> ruleIds = job.results().get(0).findings().stream().map(AuditFinding::ruleId).toList();
        assertEquals(List.of("QA-001", "QA-002", "QA-003"), ruleIds, "发现按规则号升序且三条都应命中");
        assertNotNull(job.startedAt());
        assertNotNull(job.completedAt());
        assertEquals("2.3.0", job.ruleVersion());
    }

    @Test
    void compliantSessionPassesWithNoFindings() {
        AuditService service = synchronous(500, 100);

        AuditJob job = service.submit(new AuditRequest("tenant-a", List.of(compliant("s1"))));

        assertTrue(job.results().get(0).passed());
        assertEquals(0, job.findingCount());
        assertEquals(0.0, job.findingRate());
        assertEquals(0, job.sessionsWithFindings());
    }

    @Test
    void resultsFollowSubmissionOrderUnderConcurrency() throws Exception {
        AuditService service = serviceWithVirtualThreads();
        List<AuditSessionInput> inputs = IntStream.range(0, 50)
                .mapToObj(i -> i % 2 == 0 ? violating("s-" + i) : compliant("s-" + i))
                .toList();

        AuditJob job = awaitFinished(service, service.submit(new AuditRequest("tenant-a", inputs)));

        assertEquals(50, job.processed());
        assertEquals(IntStream.range(0, 50).mapToObj(i -> "s-" + i).toList(),
                job.results().stream().map(AuditSessionResult::sessionId).toList());
        assertEquals(25, job.sessionsWithFindings());
        assertEquals(0.5, job.findingRate());
    }

    @Test
    void invalidSessionIsCountedAsFailedNotPassed() {
        AuditService service = synchronous(500, 100);
        // 负时长：AuditFact 拒绝，属于"没质检成"，不能算通过
        AuditSessionInput broken = new AuditSessionInput("s-broken", null, null, -1, "COMPLETED");

        AuditJob job = service.submit(new AuditRequest("tenant-a", List.of(broken, compliant("s-ok"))));

        assertEquals(AuditJobState.COMPLETED, job.state());
        assertEquals(2, job.processed(), "失败的会话也计入已处理");
        assertEquals(1, job.failed());
        assertEquals(1, job.results().size(), "失败会话不产生结果");
        assertEquals("s-ok", job.results().get(0).sessionId());
    }

    @Test
    void repeatedRunIsIdempotent() {
        AuditService service = synchronous(500, 100);
        AuditJob first = service.submit(new AuditRequest("tenant-a", List.of(violating("s1"))));

        AuditJob second = service.run(first.jobId());

        assertEquals(first.completedAt(), second.completedAt(), "二次执行不应重新跑");
        assertEquals(1, second.processed());
    }

    @Test
    void unknownRuleVersionFailsFastAtSubmit() {
        AuditService service = synchronous(500, 100);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.submit(new AuditRequest("tenant-a", List.of(compliant("s1")), "9.9.9")));

        assertTrue(error.getMessage().contains("不允许指定规则版本"),
                "业务质检不能自选版本；错误信息不回声版本清单（避免探测）");
        assertEquals(0, service.retainedJobCount(), "版本非法时不应创建任务");
    }

    @Test
    void tooManySessionsIsRejectedUpFront() {
        AuditService service = synchronous(2, 100);
        List<AuditSessionInput> inputs = List.of(compliant("s1"), compliant("s2"), compliant("s3"));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.submit(new AuditRequest("tenant-a", inputs)));

        assertTrue(error.getMessage().contains("too many sessions"));
        assertEquals(0, service.retainedJobCount(), "被拒的批次不应留下任务");
    }

    @Test
    void unknownJobIsEmptyAndCannotBeRun() {
        AuditService service = synchronous(500, 100);

        assertTrue(service.find("01NOTEXIST").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> service.run("01NOTEXIST"));
    }

    @Test
    void completedJobsAreEvictedWhenOverRetentionLimit() {
        AuditService service = synchronous(500, 1);
        AuditJob first = service.submit(new AuditRequest("tenant-a", List.of(compliant("s1"))));
        assertTrue(service.find(first.jobId()).isPresent());

        service.submit(new AuditRequest("tenant-a", List.of(compliant("s2"))));

        assertTrue(service.find(first.jobId()).isEmpty(), "超过驻留上限应淘汰最早完成的报告");
        assertEquals(1, service.retainedJobCount());
    }

    @Test
    void findingRateIsRoundedToFourDecimals() {
        AuditService service = synchronous(500, 100);
        List<AuditSessionInput> inputs = new ArrayList<>(List.of(violating("s1"), compliant("s2"), compliant("s3")));

        AuditJob job = service.submit(new AuditRequest("tenant-a", inputs));

        assertEquals(0.3333, job.findingRate());
    }

    @Test
    void rejectsInvalidRequestShapes() {
        assertThrows(IllegalArgumentException.class, () -> new AuditRequest(" ", List.of(compliant("s1"))));
        assertThrows(IllegalArgumentException.class, () -> new AuditRequest("tenant-a", List.of()));
        List<AuditSessionInput> withNull = new ArrayList<>();
        withNull.add(compliant("s1"));
        withNull.add(null);
        assertThrows(IllegalArgumentException.class, () -> new AuditRequest("tenant-a", withNull));
        assertThrows(IllegalArgumentException.class, () -> AuditSessionInput.of(" ", 10, "COMPLETED"));
        assertThrows(IllegalArgumentException.class, () -> AuditSessionInput.of("s1", 10, " "));
        assertThrows(IllegalArgumentException.class, () -> synchronous(0, 100));
        assertThrows(IllegalArgumentException.class, () -> synchronous(500, 0));
    }

    @Test
    void snapshotsDuringRunStayInSubmissionOrder() throws Exception {
        // 不能只断言"最终顺序"：运行中的部分报告也必须是提交顺序的子序列
        AuditService service = serviceWithVirtualThreads();
        List<AuditSessionInput> inputs = IntStream.range(0, 60)
                .mapToObj(i -> i % 3 == 0 ? violating("s-" + i) : compliant("s-" + i))
                .toList();
        List<String> submissionOrder = inputs.stream().map(AuditSessionInput::sessionId).toList();

        AuditJob job = service.submit(new AuditRequest("tenant-a", inputs));
        for (int i = 0; i < 400; i++) {
            AuditJob snapshot = service.find(job.jobId()).orElseThrow();
            List<String> seen = snapshot.results().stream().map(AuditSessionResult::sessionId).toList();
            int previousIndex = -1;
            for (String sessionId : seen) {
                int index = submissionOrder.indexOf(sessionId);
                assertTrue(index > previousIndex, "部分报告必须按提交顺序，实际: " + seen);
                previousIndex = index;
            }
            if (snapshot.finished()) {
                assertEquals(submissionOrder, seen, "完成后报告必须完整且有序");
                return;
            }
            TimeUnit.MILLISECONDS.sleep(5);
        }
        throw new AssertionError("质检任务未在超时内完成");
    }

    @Test
    void doesNotEvictOrBlockWhenAllJobsAreStillRunning() {
        ManualExecutor executor = new ManualExecutor();
        AuditService service = new AuditService(ruleExecutionService, versionSelector, executor, 500, 1);

        // 驻留上限 1，但两个任务都还没跑：既不淘汰，也不能卡在淘汰循环里
        AuditJob first = service.submit(new AuditRequest("tenant-a", List.of(compliant("s1"))));
        AuditJob second = service.submit(new AuditRequest("tenant-a", List.of(compliant("s2"))));

        assertEquals(2, service.retainedJobCount(), "正在跑的任务不能被淘汰");
        assertEquals(AuditJobState.PENDING, service.find(first.jobId()).orElseThrow().state());
        assertEquals(AuditJobState.PENDING, service.find(second.jobId()).orElseThrow().state());
    }

    @Test
    void handlesFullBatchOfFiveHundredSessions() throws Exception {
        AuditService service = serviceWithVirtualThreads();
        List<AuditSessionInput> inputs = IntStream.range(0, 500)
                .mapToObj(i -> i % 10 == 0 ? violating("s-" + i) : compliant("s-" + i))
                .toList();

        AuditJob job = awaitFinished(service, service.submit(new AuditRequest("tenant-a", inputs)));

        assertEquals(500, job.processed());
        assertEquals(500, job.results().size());
        assertEquals(50, job.sessionsWithFindings());
        assertEquals(0.1, job.findingRate());
    }

    /** 可手动排空的执行器：用于模拟"任务都在跑"的竞态 */
    private static final class ManualExecutor implements java.util.concurrent.Executor {

        private final List<Runnable> queued = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        public void execute(Runnable command) {
            queued.add(command);
        }

        @SuppressWarnings("unused")
        private int pending() {
            return queued.size();
        }
    }

    // ---------------------------------------------------------------- 工具

    private static AuditService serviceWithVirtualThreads() {
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        AuditService service = new AuditService(ruleExecutionService, versionSelector, executor, 500, 100);
        return service;
    }

    /** 轮询直到任务结束（异步执行器的用例） */
    private static AuditJob awaitFinished(AuditService service, AuditJob initial) throws InterruptedException {
        AuditJob job = initial;
        for (int i = 0; i < 200 && !job.finished(); i++) {
            TimeUnit.MILLISECONDS.sleep(25);
            job = service.find(initial.jobId()).orElseThrow();
        }
        assertTrue(job.finished(), "任务未在超时内完成：" + job.state());
        assertFalse(job.results().isEmpty());
        return job;
    }
}
