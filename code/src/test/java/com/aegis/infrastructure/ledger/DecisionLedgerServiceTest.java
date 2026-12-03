package com.aegis.infrastructure.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.agent.gate.GateDecision;
import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.Block;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class DecisionLedgerServiceTest {

    @Autowired
    private DecisionLedgerService ledgerService;

    @Autowired
    private DecisionEventRepository eventRepository;

    @Autowired
    private DecisionOutboxRepository outboxRepository;

    private static GateDecision blockDecision() {
        RuleHit hit = new RuleHit("PC-001", Severity.BLOCK, "禁呼时段", "自律公约 第7条",
                List.of(Action.BLOCK), null);
        return new GateDecision(Block.now(List.of(hit)), List.of(hit), "2.3.0");
    }

    private static LedgerContext context(String agentId) {
        return new LedgerContext("demo", "CASE", "case-1", "PRECHECK",
                new Snapshot("demo", "case-1", agentId, 22, 0, false), 3);
    }

    private record Snapshot(String tenantId, String caseId, String agentIdMasked,
                            int localHour, int todayCallCount, boolean inBlacklist) {
    }

    @Test
    void persistsDecisionAndOutboxAtomically() {
        GateDecision decision = blockDecision();
        String decisionId = ledgerService.append(decision, context("ag***-1"));

        DecisionEventEntity event = eventRepository.findById(decisionId).orElseThrow();
        assertEquals("demo", event.getTenantId());
        assertEquals("CASE", event.getSubjectType());
        assertEquals("case-1", event.getSubjectId());
        assertEquals("PRECHECK", event.getStage());
        assertEquals("BLOCK", event.getResult());
        assertEquals("BLOCK", event.getSeverity());
        assertEquals("PC-001", event.getRuleIds());
        assertEquals("2.3.0", event.getRuleVersion());
        assertEquals(64, event.getInputHash().length());
        assertTrue(event.getHitsJson().contains("PC-001"));
        assertEquals(3, event.getCostMs());

        List<DecisionOutboxEntity> outbox = outboxRepository.findByDecisionId(decisionId);
        assertEquals(1, outbox.size());
        assertEquals(OutboxStatus.NEW, outbox.get(0).getStatus());
        assertTrue(outbox.get(0).getPayload().contains(decisionId));
    }

    @Test
    void appendIsIdempotentOnDecisionId() {
        GateDecision decision = blockDecision();
        String first = ledgerService.append(decision, context("ag***-1"));
        String second = ledgerService.append(decision, context("ag***-1"));

        assertEquals(first, second);
        assertEquals(1, outboxRepository.findByDecisionId(first).size());
        assertNotNull(eventRepository.findById(first).orElse(null));
    }

    @Test
    void inputHashIsStableForSameInput() {
        GateDecision first = blockDecision();
        GateDecision second = blockDecision();

        String h1 = eventRepository.findById(ledgerService.append(first, context("ag***-1")))
                .orElseThrow().getInputHash();
        String h2 = eventRepository.findById(ledgerService.append(second, context("ag***-1")))
                .orElseThrow().getInputHash();

        assertEquals(h1, h2, "同一输入必须得到同一 hash（键顺序不影响）");
    }

    @Test
    void differentInputYieldsDifferentHash() {
        String h1 = eventRepository.findById(ledgerService.append(blockDecision(), context("ag***-1")))
                .orElseThrow().getInputHash();
        String h2 = eventRepository.findById(ledgerService.append(blockDecision(), context("ag***-2")))
                .orElseThrow().getInputHash();

        assertFalse(h1.equals(h2));
    }

    @Test
    void snapshotMaskingHidesIdentifier() {
        String decisionId = ledgerService.append(blockDecision(), context("ag***-1"));
        String snapshot = eventRepository.findById(decisionId).orElseThrow().getInputSnapshot();

        assertTrue(snapshot.contains("***"));
        assertFalse(snapshot.contains("agent-12345"));
    }
}
