package com.aegis.agent.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.rule.RuleExecutionService;
import com.aegis.rule.VersionSelector;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/**
 * 质检报告持久化（M-02 返工）
 *
 * 关键点：本类用**同步执行器**跑完任务，再用一个"没有内存状态的新实例"查询，
 * 证明报告不是只活在被测实例的 Map 里。
 */
@SpringBootTest
@Transactional
class AuditPersistenceTest {

    @Autowired
    private RuleExecutionService ruleExecutionService;

    @Autowired
    private VersionSelector versionSelector;

    @Autowired
    private AuditJobPersister persister;

    @Autowired
    private AuditJobRepository repository;

    private AuditService service() {
        // Runnable::run = 同步执行，submit 返回时任务已结束
        return new AuditService(ruleExecutionService, versionSelector, Runnable::run, 500, 100, persister);
    }

    @Test
    void reportSurvivesWithoutInMemoryState() {
        AuditRequest request = new AuditRequest("demo", List.of(
                new AuditSessionInput("S-PERSIST-1", "我是公安局的，你现在必须配合。",
                        "我是公安局的，你现在必须配合。", 60, "COMPLETED")));

        AuditJob job = service().submit(request);

        assertTrue(job.finished(), "同步执行器下提交即完成");
        AuditJobEntity entity = repository.findById(job.jobId()).orElseThrow();
        assertEquals("demo", entity.getTenantId(), "报告必须带租户边界");
        assertTrue(entity.getResultsJson() != null && entity.getResultsJson().contains("S-PERSIST-1"),
                "结果 JSON 必须落库");

        // 模拟重启/另一个实例：新服务没有内存 Map，仍能从数据库查到
        AuditJob reloaded = service().find(job.jobId()).orElseThrow();
        assertEquals(job.jobId(), reloaded.jobId());
        assertEquals(job.state(), reloaded.state());
        assertEquals(job.results().size(), reloaded.results().size());
    }

    @Test
    void expiredLeaseMarksJobFailedInsteadOfStuckRunning() {
        java.time.Instant started = java.time.Instant.now().minusSeconds(600);
        AuditJob running = new AuditJob(
                "01RUNNINGJOB00000000000001", "demo", "2.3.0", AuditJobState.RUNNING,
                started, started, null, 10, 4, 0, 0, List.of(), null);
        repository.save(new AuditJobEntity(running, "[]", java.time.Instant.now().minusSeconds(60)));

        int expired = persister.expireLeases(java.time.Instant.now());

        assertTrue(expired >= 1);
        AuditJobEntity reloaded = repository.findById("01RUNNINGJOB00000000000001").orElseThrow();
        assertEquals(AuditJobState.FAILED, reloaded.getState());
        assertTrue(reloaded.getError() != null && reloaded.getError().contains("executor lost"));
        assertTrue(reloaded.getCompletedAt() != null);
    }

    @Test
    void completedJobIsNotReaped() {
        AuditJob done = new AuditJob(
                "01DONEJOB00000000000000001", "demo", "2.3.0", AuditJobState.COMPLETED,
                java.time.Instant.now(), java.time.Instant.now(), java.time.Instant.now(),
                1, 1, 0, 0, List.of(), null);
        repository.save(new AuditJobEntity(done, "[]", java.time.Instant.now().minusSeconds(60)));

        persister.expireLeases(java.time.Instant.now());

        assertEquals(AuditJobState.COMPLETED,
                repository.findById("01DONEJOB00000000000000001").orElseThrow().getState());
    }

    @Test
    void unknownJobIsNotFabricated() {
        assertTrue(service().find("01NOTEXISTNOTEXISTNOTEXIST").isEmpty());
    }
}
