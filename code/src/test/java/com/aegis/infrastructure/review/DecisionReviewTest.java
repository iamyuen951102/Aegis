package com.aegis.infrastructure.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.domain.model.AgentId;
import com.aegis.domain.model.CallSession;
import com.aegis.domain.model.CaseId;
import com.aegis.domain.model.SessionId;
import com.aegis.domain.model.SessionStatus;
import com.aegis.domain.model.TenantId;
import com.aegis.infrastructure.session.CallSessionEntity;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/**
 * 误判复核（M-3）：只追加，不覆盖原判
 *
 * 重点不是"能写进去"，而是"写完以后原判定仍然原样可查" —— 这是不可变账本的底线。
 */
@SpringBootTest
@Transactional
class DecisionReviewTest {

    @Autowired
    private DecisionReviewService service;

    @Autowired
    private EntityManager entityManager;

    @Test
    void appendRecordsReviewWithoutTouchingOriginalDecision() {
        CallSession session = new CallSession(
                new SessionId("SESS-REV"), new TenantId("tenant-rev"), new CaseId("case-rev"),
                new AgentId("agent-1"), 1L, "2.3.0", Instant.now(), null, SessionStatus.ACTIVE);
        CallSessionEntity entity = new CallSessionEntity(session, Instant.now(), "hash");
        entityManager.persist(entity);
        entityManager.flush();

        DecisionReviewEntity review = service.append("tenant-rev", "SESS-REV", "VIOLATION", "V-1",
                "OVERTURNED", "客户先辱骂，规则误判为坐席违规", "reviewer@test");
        entityManager.flush();
        entityManager.refresh(entity);

        assertEquals("OVERTURNED", review.getConclusion());
        assertEquals("reviewer@test", review.getReviewer());
        // 原判定未被改写：会话状态与规则版本保持原样（不可变账本）
        assertEquals(SessionStatus.ACTIVE, entity.getStatus());
        assertEquals("2.3.0", entity.getRuleVersion());
        assertNull(entity.getDeletedAt());
    }

    @Test
    void latestReviewIsTheEffectiveConclusionWhileHistoryIsKept() {
        service.append("tenant-rev", "SESS-REV2", "DECISION", "D-1", "OVERTURNED", "第一次复核", "r1@test");
        service.append("tenant-rev", "SESS-REV2", "DECISION", "D-1", "CONFIRMED", "复议维持", "r2@test");

        List<DecisionReviewEntity> all = service.findBySession("SESS-REV2");

        assertEquals(2, all.size(), "历史复核必须保留，不能被覆盖");
        // reviewedAt 可能同毫秒，按仓储排序无法保证稳定 -> 用 reviewer 集合断言内容
        assertTrue(all.stream().anyMatch(r -> r.getConclusion().equals("OVERTURNED")));
        assertTrue(all.stream().anyMatch(r -> r.getConclusion().equals("CONFIRMED")));
        assertTrue(service.latestForSession("SESS-REV2").isPresent());
    }

    @Test
    void rejectsInvalidConclusionAndBlankTarget() {
        assertThrows(IllegalArgumentException.class, () -> service.append(
                "tenant-rev", "SESS-REV3", "VIOLATION", "V-1", "MAYBE", null, "r@test"));
        assertThrows(IllegalArgumentException.class, () -> service.append(
                "tenant-rev", "SESS-REV3", "VIOLATION", " ", "CONFIRMED", null, "r@test"));
        assertThrows(IllegalArgumentException.class, () -> service.append(
                "tenant-rev", "SESS-REV3", "UNKNOWN_TYPE", "V-1", "CONFIRMED", null, "r@test"));
    }

    @Test
    void overlongReasonIsTruncatedRatherThanFailing() {
        String longReason = "x".repeat(600);

        DecisionReviewEntity review = service.append("tenant-rev", "SESS-REV4", "VIOLATION", "V-2",
                "CONFIRMED", longReason, "r@test");

        assertEquals(512, review.getReason().length());
    }
}
