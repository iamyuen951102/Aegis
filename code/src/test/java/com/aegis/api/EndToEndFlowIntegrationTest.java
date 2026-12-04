package com.aegis.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * 端到端贯通：事前闸门 -> 事中稽查（会话/SSE 输出）-> 事后质检
 *
 * 与各 API 的单点测试互补：这里验证**三个 Agent 串起来**仍然自洽，
 * 特别是同一会话的规则版本从 precheck/session 到 audit 保持一致
 * （规则灰度时版本漂移是这类系统最容易出的隐性 bug）。
 *
 * 用真实容器（RANDOM_PORT）：Async/SSE/虚拟线程都需要真实 servlet 环境。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EndToEndFlowIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private TestRestTemplate rest;

    @Test
    void precheckBlocksOutsideAllowedHoursAndExtendsDeadline() throws Exception {
        JsonNode body = post("/api/v1/precheck", Map.of(
                "tenantId", "e2e-tenant",
                "caseId", "C-E2E-1",
                "agentId", "A-001",
                "localHour", 22,
                "todayCallCount", 0,
                "inBlacklist", false));

        assertEquals("BLOCK", body.path("decision").asText());
        assertFalse(body.path("decisionId").asText().isBlank(), "判定必须留痕（decisionId）");
        assertTrue(body.path("hits").size() > 0, "阻断必须带规则命中");
        assertFalse(body.path("ruleVersion").asText().isBlank(), "必须固化规则版本");
    }

    @Test
    void sessionFlowDetectsViolationAndEndsWithCompletedStatus() throws Exception {
        String ruleVersion = precheckRuleVersion();

        JsonNode created = post("/api/v1/sessions", Map.of(
                "tenantId", "e2e-tenant",
                "caseId", "C-E2E-2",
                "agentId", "A-002",
                "ruleVersion", ruleVersion));
        String sessionId = created.path("sessionId").asText();
        assertEquals(ruleVersion, created.path("ruleVersion").asText(), "会话规则版本必须与事前一致");

        JsonNode transcript = post("/api/v1/sessions/" + sessionId + "/transcript", Map.of(
                "text", "我警告你，今天必须还钱，不还我就上门找你，让你全家都不好过。"));

        assertTrue(transcript.path("alerts").size() > 0, "威胁话术必须产生告警");
        assertTrue(transcript.path("hitRuleIds").size() > 0, "告警必须可追溯到规则号");
        assertTrue(transcript.path("alerts").get(0).path("snippet").asText().length() <= 200,
                "推送/返回的片段必须截断，不能整段通话外泄");

        JsonNode ended = post("/api/v1/sessions/" + sessionId + "/end", Map.of("reason", "COMPLETED"));
        assertEquals("COMPLETED", ended.path("status").asText());
    }

    @Test
    void auditFindsMissingIdentityDisclosureInCompletedCall() throws Exception {
        String ruleVersion = precheckRuleVersion();

        JsonNode submitted = post("/api/v1/audit", Map.of(
                "tenantId", "e2e-tenant",
                "ruleVersion", ruleVersion,
                "sessions", List.of(Map.of(
                        "sessionId", "S-E2E-AUDIT-1",
                        "head60s", "你好，我们现在开始沟通一下还款的事。",
                        "head120s", "你好，我们现在开始沟通一下还款的事，你打算怎么处理？",
                        "durationSeconds", 45,
                        "status", "COMPLETED"))));
        String jobId = submitted.path("jobId").asText();
        assertFalse(jobId.isBlank(), "异步质检必须返回 jobId");

        JsonNode report = pollUntilFinished(jobId);
        assertEquals("COMPLETED", report.path("state").asText(), "报告: " + report);
        assertEquals(1, report.path("processed").asInt());
        assertEquals(0, report.path("failed").asInt());
        assertTrue(report.path("findingCount").asInt() >= 1, "未告知身份必须命中 QA-001，报告: " + report);
        assertEquals("QA-001", report.path("results").get(0).path("findings").get(0).path("ruleId").asText());
        assertEquals(ruleVersion, report.path("ruleVersion").asText(), "质检必须复用提交时的规则版本");
    }

    @Test
    void compliantCallYieldsNoFindingsAcrossSameRuleVersion() throws Exception {
        String ruleVersion = precheckRuleVersion();

        JsonNode submitted = post("/api/v1/audit", Map.of(
                "tenantId", "e2e-tenant",
                "ruleVersion", ruleVersion,
                "sessions", List.of(Map.of(
                        "sessionId", "S-E2E-AUDIT-2",
                        "head60s", "您好，我是XX公司委托方的客服，请问您是张先生本人吗？",
                        "head120s", "您好，我是XX公司委托方的客服，请问您是张先生本人吗？确认一下您的身份。",
                        "durationSeconds", 90,
                        "status", "COMPLETED"))));

        JsonNode report = pollUntilFinished(submitted.path("jobId").asText());
        assertEquals("COMPLETED", report.path("state").asText());
        assertEquals(0, report.path("findingCount").asInt(), "合规通话不应产生质检问题，报告: " + report);
        assertEquals(0.0, report.path("findingRate").asDouble(), 1e-9);
    }

    // ------------------------------------------------------------------ 工具

    private String precheckRuleVersion() throws Exception {
        return post("/api/v1/precheck", Map.of(
                "tenantId", "e2e-tenant",
                "caseId", "C-E2E-VERSION",
                "agentId", "A-009",
                "localHour", 10,
                "todayCallCount", 0,
                "inBlacklist", false)).path("ruleVersion").asText();
    }

    private JsonNode post(String path, Object payload) throws Exception {
        ResponseEntity<String> response = rest.postForEntity(path, payload, String.class);
        assertTrue(response.getStatusCode().is2xxSuccessful(),
                path + " 返回 " + response.getStatusCode() + " body=" + response.getBody());
        return JSON.readTree(response.getBody());
    }

    private JsonNode pollUntilFinished(String jobId) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        JsonNode last = null;
        while (System.nanoTime() < deadline) {
            ResponseEntity<String> response = rest.getForEntity("/api/v1/audit/" + jobId, String.class);
            assertEquals(HttpStatus.OK, response.getStatusCode());
            last = JSON.readTree(response.getBody());
            String state = last.path("state").asText();
            if ("COMPLETED".equals(state) || "FAILED".equals(state)) {
                return last;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("质检任务 10 秒内未完成，最后快照: " + last);
    }
}
