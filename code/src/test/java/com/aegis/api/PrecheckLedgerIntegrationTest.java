package com.aegis.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aegis.infrastructure.ledger.DecisionEventEntity;
import com.aegis.infrastructure.ledger.DecisionEventRepository;
import com.aegis.infrastructure.ledger.DecisionOutboxRepository;
import com.aegis.infrastructure.ledger.OutboxStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 接口 -> 留痕 的端到端验证：判定返回的同时，decision_event 与 decision_outbox 必须已落库
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PrecheckLedgerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DecisionEventRepository eventRepository;

    @Autowired
    private DecisionOutboxRepository outboxRepository;

    @Test
    void blockedPrecheckIsLedgeredWithOutboxEvent() throws Exception {
        String body = """
                {"tenantId":"demo","caseId":"case-ledger","agentId":"agent-12345",
                 "localHour":22,"todayCallCount":0,"inBlacklist":false}
                """;

        String response = mockMvc.perform(post("/api/v1/precheck")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        JsonNode json = objectMapper.readTree(response);
        String decisionId = json.get("decisionId").asText();

        DecisionEventEntity event = eventRepository.findById(decisionId).orElseThrow();
        assertEquals("BLOCK", event.getResult());
        assertEquals("PRECHECK", event.getStage());
        assertEquals("CASE", event.getSubjectType());
        assertEquals("case-ledger", event.getSubjectId());
        assertTrue(event.getRuleIds().contains("PC-001"));
        assertEquals("2.3.0", event.getRuleVersion());
        assertTrue(event.getInputSnapshot().contains("***"), "agentId 必须脱敏");
        assertTrue(event.getCostMs() >= 0);

        var outbox = outboxRepository.findByDecisionId(decisionId);
        assertEquals(1, outbox.size());
        assertEquals(OutboxStatus.NEW, outbox.get(0).getStatus());
    }

    @Test
    void passedPrecheckIsAlsoLedgered() throws Exception {
        String body = """
                {"tenantId":"demo","caseId":"case-pass","localHour":12,
                 "todayCallCount":0,"inBlacklist":false}
                """;

        String response = mockMvc.perform(post("/api/v1/precheck")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String decisionId = objectMapper.readTree(response).get("decisionId").asText();
        DecisionEventEntity event = eventRepository.findById(decisionId).orElseThrow();

        assertEquals("PASS", event.getResult());
        assertTrue(event.getRuleIds() == null || event.getRuleIds().isEmpty());
        assertEquals(1, outboxRepository.findByDecisionId(decisionId).size(), "PASS 也要留痕并可投递");
    }
}
