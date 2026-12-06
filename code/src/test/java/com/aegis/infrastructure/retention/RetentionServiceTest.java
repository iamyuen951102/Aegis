package com.aegis.infrastructure.retention;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.agent.audit.AuditJob;
import com.aegis.agent.audit.AuditJobEntity;
import com.aegis.agent.audit.AuditJobState;
import com.aegis.domain.model.AgentId;
import com.aegis.domain.model.CallSession;
import com.aegis.domain.model.CaseId;
import com.aegis.domain.model.SessionId;
import com.aegis.domain.model.SessionStatus;
import com.aegis.domain.model.TenantId;
import com.aegis.infrastructure.ledger.DecisionEventEntity;
import com.aegis.infrastructure.session.CallSessionEntity;
import com.aegis.infrastructure.violation.ViolationEntity;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/**
 * 数据生命周期（C-2/C-6/C-7）
 *
 * 验证三阶段语义：匿名化软删除 -> 保留 365 天 -> 物理删除；
 * 以及 legal_hold 在所有阶段都优先于清理动作。
 */
@SpringBootTest(properties = {
        "aegis.retention.enabled=true",
        "aegis.retention.anonymization-secret=test-secret",
        "aegis.retention.session-retention=1d",
        "aegis.retention.violation-retention=1d",
        "aegis.retention.decision-event-retention=1d",
        "aegis.retention.purge-after-anonymized-days=30d",
        // 关闭定时触发，避免后台线程与断言竞态
        "aegis.retention.initial-delay-ms=86400000"
})
@Transactional
class RetentionServiceTest {

    @Autowired
    private RetentionService retention;

    @Autowired
    private LegalHoldService legalHold;

    @Autowired
    private EntityManager entityManager;

    private static Instant daysAgo(long days) {
        return Instant.now().minus(days, ChronoUnit.DAYS);
    }

    private CallSessionEntity persistSession(String sessionId, String agentId, Instant startedAt, boolean legalHold) {
        CallSession session = new CallSession(
                new SessionId(sessionId),
                new TenantId("tenant-ret"),
                new CaseId("case-ret"),
                new AgentId(agentId),
                1L,
                "2.3.0",
                startedAt,
                null,
                SessionStatus.ACTIVE);
        CallSessionEntity entity = new CallSessionEntity(session, Instant.now(), "hash");
        entity.setLegalHold(legalHold);
        entityManager.persist(entity);
        return entity;
    }

    @Test
    void dryRunCountsWithoutModifying() {
        CallSessionEntity session = persistSession("SESS-DRY", "A-1", daysAgo(10), false);

        RetentionService.RetentionReport report = retention.runOnce(true);

        assertTrue(report.dryRun());
        assertTrue(report.anonymizedSessions() >= 1);
        assertEquals(0, session.getDeletedAt() == null ? 0 : 1, "dry-run 不能修改数据");
        assertNull(session.getAnonymizedAt());
    }

    @Test
    void expiredSessionIsAnonymizedWithPseudonymAndHourTruncation() {
        CallSessionEntity session = persistSession("SESS-ANON", "agent-42", daysAgo(10), false);

        retention.runOnce(false);
        entityManager.flush();
        entityManager.refresh(session);

        assertNotNull(session.getAnonymizedAt());
        assertNotNull(session.getDeletedAt());
        assertTrue(session.getAgentId().startsWith("anon-"),
                "坐席 ID 必须伪名化，实际: " + session.getAgentId());
        assertFalse(session.getAgentId().contains("agent-42"));
        assertEquals(0, session.getStartedAt().atZone(java.time.ZoneOffset.UTC).getMinute());
        assertEquals(0, session.getStartedAt().atZone(java.time.ZoneOffset.UTC).getSecond());
    }

    @Test
    void legalHoldSkipsAnonymizationAndPurge() {
        // 已匿名化且超过物理删除期限，但处于保全：必须原样保留
        CallSessionEntity session = persistSession("SESS-HOLD", "agent-9", daysAgo(400), true);
        session.anonymize("anon-keep", daysAgo(400).truncatedTo(ChronoUnit.HOURS), daysAgo(400));
        entityManager.flush();

        retention.runOnce(false);
        entityManager.flush();

        List<CallSessionEntity> still = entityManager.createQuery(
                        "select s from CallSessionEntity s where s.sessionId = :id", CallSessionEntity.class)
                .setParameter("id", "SESS-HOLD")
                .getResultList();
        assertEquals(1, still.size(), "保全中的证据不能被物理删除");
        assertEquals("anon-keep", still.get(0).getAgentId(), "保全中的会话不能被再次处理");
    }

    @Test
    void anonymizedRowsPastPurgeWindowAreDeleted() {
        CallSessionEntity session = persistSession("SESS-PURGE", "A-2", daysAgo(400), false);
        session.anonymize("anon-x", daysAgo(400).truncatedTo(ChronoUnit.HOURS), daysAgo(400));
        entityManager.flush();

        retention.runOnce(false);
        entityManager.flush();

        List<?> remaining = entityManager.createQuery(
                        "select s from CallSessionEntity s where s.sessionId = :id")
                .setParameter("id", "SESS-PURGE")
                .getResultList();
        assertTrue(remaining.isEmpty(), "匿名化超过 purge-after-anonymized-days 后应物理删除");
    }

    @Test
    void violationSnippetAndDecisionSnapshotAreCleared() {
        ViolationEntity violation = new ViolationEntity(
                "V-1", "SESS-V", "tenant-ret", "case-ret", "RT-001", "HIGH", "威胁性表述",
                "催收行为禁止性规定", "ALERT", "AGENT", 1L,
                "你再不还钱我就上门找你", daysAgo(10));
        entityManager.persist(violation);
        DecisionEventEntity decision = new DecisionEventEntity(
                "D-1", "tenant-ret", "CASE", "case-123", "2.3.0", null, "GUARD", "BLOCK", "HIGH",
                "RT-001", "input-hash", "{\"snippet\":\"原文\"}", "[]", 1, daysAgo(10));
        entityManager.persist(decision);
        entityManager.flush();

        retention.runOnce(false);
        entityManager.flush();
        entityManager.refresh(violation);
        entityManager.refresh(decision);

        assertNull(violation.getSnippet(), "命中原文必须清除");
        assertEquals("{}", decision.getInputSnapshot(), "输入快照必须清除");
        assertTrue(decision.getSubjectId().startsWith("anon-"), "主体 ID 必须伪名化");
        // 事实（结论/规则号）保留：追责需要事实，不需要原文
        assertEquals("BLOCK", decision.getResult());
    }

    @Test
    void auditResultsAreClearedAfterRetention() {
        AuditJob job = new AuditJob("J-1", "tenant-ret", "2.3.0", AuditJobState.COMPLETED,
                daysAgo(10), daysAgo(10), daysAgo(10), 1, 1, 0, 1, List.of(), null);
        AuditJobEntity entity = new AuditJobEntity(job, "{\"findings\":[]}");
        entityManager.persist(entity);
        entityManager.flush();

        retention.runOnce(false);
        entityManager.flush();
        entityManager.refresh(entity);

        assertNull(entity.getResultsJson());
        assertNotNull(entity.getAnonymizedAt());
    }

    @Test
    void purgeSessionNowRefusesWhenUnderLegalHold() {
        persistSession("SESS-CONSENT", "A-3", daysAgo(1), false);
        legalHold.setLegalHold("SESS-CONSENT", true, "admin@test");
        entityManager.flush();

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> retention.purgeSessionNow("SESS-CONSENT"));
        assertTrue(e.getMessage().contains("legal hold"));
    }

    @Test
    void purgeSessionNowDeletesWhenConsentGiven() {
        persistSession("SESS-CONSENT-2", "A-4", daysAgo(1), false);
        entityManager.flush();

        assertEquals(1, retention.purgeSessionNow("SESS-CONSENT-2"));
        assertEquals(0, retention.purgeSessionNow("SESS-CONSENT-2"), "重复删除幂等返回 0");
    }

    @Test
    void legalHoldIsIdempotentAndAudited() {
        persistSession("SESS-AUDIT", "A-5", daysAgo(1), false);

        assertTrue(legalHold.setLegalHold("SESS-AUDIT", true, "admin@test"));
        assertFalse(legalHold.setLegalHold("SESS-AUDIT", true, "admin@test"), "重复开启应幂等");

        Long audits = entityManager.createQuery(
                        "select count(d) from DecisionEventEntity d where d.subjectId = :id and d.stage = 'ADMIN'",
                        Long.class)
                .setParameter("id", "SESS-AUDIT")
                .getSingleResult();
        assertEquals(1L, audits, "保全变更必须留下可查审计，而不是只写日志");
    }

    @Test
    void missingSecretRefusesToRun() {
        RetentionService noSecret = new RetentionService(RetentionPolicy.defaults().withEnabled(true).withSecret(""));
        // 手工装配的实例没有 EntityManager，但缺密钥会在使用它之前返回
        RetentionService.RetentionReport report = noSecret.runOnce(false);

        assertTrue(report.skipped());
        assertTrue(report.skipReason().contains("secret"));
    }

    @Test
    void pseudonymIsDeterministicAndSecretDependent() {
        String a = RetentionService.pseudonymize("agent-1", "s1");
        assertEquals(a, RetentionService.pseudonymize("agent-1", "s1"));
        assertTrue(a.startsWith("anon-"));
        assertFalse(a.equals(RetentionService.pseudonymize("agent-1", "s2")), "换密钥必须换伪名");
        assertNull(RetentionService.pseudonymize(null, "s1"));
        assertEquals(Duration.ofDays(365), RetentionPolicy.defaults().purgeAfterAnonymizedDays());
    }
}
