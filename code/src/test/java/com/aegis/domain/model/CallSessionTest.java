package com.aegis.domain.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class CallSessionTest {

    private final TenantId tenantId = new TenantId("demo");
    private final CaseId caseId = new CaseId("case-1");
    private final AgentId agentId = new AgentId("agent-1");

    private CallSession activeSession() {
        return CallSession.create(tenantId, caseId, agentId, 1L, "2.3.0");
    }

    @Test
    void createGeneratesOwnSessionIdNotReusingDecisionId() {
        CallSession session = activeSession();

        assertEquals(26, session.sessionId().value().length(), "ULID 长度应为 26");
        assertNotEquals(DecisionId.generate().value(), session.sessionId().value());
        assertEquals(SessionStatus.ACTIVE, session.status());
    }

    @Test
    void completeMovesActiveToCompleted() {
        CallSession session = activeSession().complete();

        assertEquals(SessionStatus.COMPLETED, session.status());
        assertNotNull(session.endedAt());
    }

    @Test
    void abortMovesActiveToAborted() {
        assertEquals(SessionStatus.ABORTED, activeSession().abort().status());
    }

    @Test
    void cannotAbortCompletedSession() {
        CallSession completed = activeSession().complete();

        assertThrows(IllegalStateException.class, completed::abort);
        assertThrows(IllegalStateException.class, completed::complete);
    }

    @Test
    void cannotCompleteAbortedSession() {
        assertThrows(IllegalStateException.class, () -> activeSession().abort().complete());
    }

    @Test
    void rejectsBlankRuleVersionAndNonPositivePackageId() {
        assertThrows(IllegalArgumentException.class,
            () -> CallSession.create(tenantId, caseId, agentId, 1L, " "));
        assertThrows(IllegalArgumentException.class,
            () -> CallSession.create(tenantId, caseId, agentId, 0L, "2.3.0"));
    }

    @Test
    void rejectsNullIdentifiers() {
        assertThrows(NullPointerException.class,
            () -> CallSession.create(null, caseId, agentId, 1L, "2.3.0"));
    }
}
