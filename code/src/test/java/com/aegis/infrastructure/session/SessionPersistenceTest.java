package com.aegis.infrastructure.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.aegis.domain.model.CallSession;
import com.aegis.domain.model.SessionStatus;
import com.aegis.domain.model.Speaker;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 会话元数据持久化（P1-4）
 *
 * 验证：创建/结束落库；重启后陈旧 ACTIVE 被回收；别的实例上的 ACTIVE 返回 410 而非 404。
 */
@SpringBootTest
@Transactional
class SessionPersistenceTest {

    @Autowired
    private SessionManager sessionManager;

    @Autowired
    private SessionRegistry registry;

    @Autowired
    private CallSessionRepository repository;

    @Test
    void createAndEndArePersisted() {
        SessionManager.CreatedSession created =
                sessionManager.create("tenant-persist", "C-PERSIST", "A-1", null);

        CallSessionEntity active = repository.findById(created.sessionId()).orElseThrow();
        assertEquals(SessionStatus.ACTIVE, active.getStatus());
        assertEquals("tenant-persist", active.getTenantId());
        assertEquals(created.ruleVersion(), active.getRuleVersion());
        assertNotNull(active.getStartedAt());

        sessionManager.end(created.sessionId(), false);

        CallSessionEntity ended = repository.findById(created.sessionId()).orElseThrow();
        assertEquals(SessionStatus.COMPLETED, ended.getStatus());
        assertNotNull(ended.getEndedAt());
    }

    @Test
    void activeSessionOnAnotherInstanceReturns410() {
        String sessionId = "01OTHERSESSION000000000001";
        CallSession session = CallSession.create(
                new com.aegis.domain.model.TenantId("tenant-other"),
                new com.aegis.domain.model.CaseId("C-OTHER"),
                new com.aegis.domain.model.AgentId("A-9"),
                1L, "2.3.0");
        repository.save(new CallSessionEntity(session, Instant.now()));

        // 内存里没有这个会话（模拟请求落到另一实例），但库里仍 ACTIVE -> 410
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> sessionManager.transcript(session.sessionId().value(), Speaker.AGENT, "您好"));
        assertEquals(HttpStatus.GONE, error.getStatusCode());

        // 未知会话仍是 404
        ResponseStatusException missing = assertThrows(ResponseStatusException.class,
                () -> sessionManager.transcript("01NOSUCHSESSION00000000001", Speaker.AGENT, "您好"));
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
    }

    @Test
    void staleActiveSessionsAreReclaimed() {
        CallSession session = CallSession.create(
                new com.aegis.domain.model.TenantId("tenant-stale"),
                new com.aegis.domain.model.CaseId("C-STALE"),
                new com.aegis.domain.model.AgentId("A-1"),
                1L, "2.3.0");
        repository.save(new CallSessionEntity(session, Instant.now().minusSeconds(7200)));

        Instant now = Instant.now();
        assertEquals(1, registry.expireStale(now, now.minusSeconds(3600)));

        CallSessionEntity reclaimed = repository.findById(session.sessionId().value()).orElseThrow();
        assertEquals(SessionStatus.ABORTED, reclaimed.getStatus());
        assertNotNull(reclaimed.getEndedAt());
    }
}
