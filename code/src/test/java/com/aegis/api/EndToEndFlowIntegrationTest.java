package com.aegis.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.infrastructure.ledger.DecisionEventEntity;
import com.aegis.infrastructure.ledger.DecisionEventRepository;
import com.aegis.infrastructure.violation.ViolationEntity;
import com.aegis.infrastructure.violation.ViolationRepository;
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
 * 端到端贯通：事前闸门 -> 事中稽查（含落库）-> 事后质检
 *
 * 与各 API 的单点测试互补，这里只验证四件事：
 * 1. **留痕与落库可查**：precheck 的 decisionId 能在 `decision_event` 查到（不是纯回显）；
 *    事中告警的 violationId 能在 violation 表查到，且 caseId/规则/脱敏片段一致。
 * 2. **接口契约**：告警载荷不含通话原文（隐私红线），原文只以脱敏片段落库。
 * 3. **版本口径**：会话固化为事前同一版本；未知版本在提交期 422，不会变成"整批质检失败"。
 * 4. **质检独立性**：当前 Agent 之间**不共享**告警数据 —— audit 只接收调用方给的会话快照
 *    （`AuditSessionInput` 没有 caseId/violationId 字段），因此这里用"同一 sessionId + 同一段转写"
 *    对齐同一通电话，而不是假装 audit 读到了事中告警。
 *
 * 用真实容器（RANDOM_PORT）：异步执行器与 SSE 都需要真实 servlet 环境。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EndToEndFlowIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TENANT = "e2e-tenant";
    private static final String THREAT_TEXT =
            "我警告你，今天必须还钱，不还我就上门找你，让你全家都不好过。";

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ViolationRepository violationRepository;

    @Autowired
    private DecisionEventRepository decisionEventRepository;

    @Test
    void precheckAndGuardProduceQueryableRecordsAndAuditReusesSameRuleVersion() throws Exception {
        // 1. 事前：合规时段放行，记下 caseId / ruleVersion / decisionId
        JsonNode precheck = post("/api/v1/precheck", Map.of(
                "tenantId", TENANT,
                "caseId", "C-E2E-CHAIN",
                "agentId", "A-001",
                "localHour", 10,
                "todayCallCount", 0,
                "inBlacklist", false));
        assertEquals("PASS", precheck.path("decision").asText(), "10 点、无命中应放行: " + precheck);
        String ruleVersion = precheck.path("ruleVersion").asText();
        String decisionId = precheck.path("decisionId").asText();
        assertFalse(decisionId.isBlank(), "事前判定必须留痕");

        DecisionEventEntity ledger = decisionEventRepository.findById(decisionId).orElse(null);
        assertNotNull(ledger, "decisionId 必须能在留痕表查到，decisionId=" + decisionId);
        assertEquals(TENANT, ledger.getTenantId());
        assertEquals("CASE", ledger.getSubjectType(), "留痕主体应为案件");
        assertEquals("C-E2E-CHAIN", ledger.getSubjectId(), "留痕应指向同一案件");
        assertEquals(ruleVersion, ledger.getRuleVersion(), "留痕必须固化判定所用版本");

        // 2. 事中：同一 caseId + 同一规则版本开会话
        JsonNode created = post("/api/v1/sessions", Map.of(
                "tenantId", TENANT,
                "caseId", "C-E2E-CHAIN",
                "agentId", "A-001",
                "ruleVersion", ruleVersion));
        String sessionId = created.path("sessionId").asText();
        assertEquals(ruleVersion, created.path("ruleVersion").asText(), "会话应固化为事前同一版本");

        // 3. 注入威胁话术 -> 告警 + 落库
        JsonNode transcript = post("/api/v1/sessions/" + sessionId + "/transcript", Map.of("text", THREAT_TEXT));
        assertTrue(transcript.path("alerts").size() > 0, "威胁话术必须告警: " + transcript);
        JsonNode firstAlert = transcript.path("alerts").get(0);
        String violationId = firstAlert.path("violationId").asText();
        assertFalse(violationId.isBlank(), "告警必须带可查询的 violationId");

        // 契约：载荷不含原文（原文只以脱敏形式落库）
        assertFalse(firstAlert.has("snippet"), "告警载荷不得包含通话语料: " + firstAlert);

        ViolationEntity persisted = violationRepository.findById(violationId).orElse(null);
        assertNotNull(persisted, "告警必须已落库，violationId=" + violationId);
        assertEquals(sessionId, persisted.getSessionId());
        assertEquals("C-E2E-CHAIN", persisted.getCaseId(), "落库记录应保留同一 caseId");
        assertNotNull(persisted.getSnippet(), "库内需要脱敏片段供事后核查");
        assertTrue(persisted.getSnippet().length() <= 20,
                "落库片段必须脱敏截断（8+…+8），实际长度 " + persisted.getSnippet().length());

        // 4. 结束会话
        // 注意：end 只接受 query 参数 aborted（默认 false），请求体不会被读取
        ResponseEntity<String> endResponse =
                rest.postForEntity("/api/v1/sessions/" + sessionId + "/end?aborted=false", null, String.class);
        assertEquals(HttpStatus.OK, endResponse.getStatusCode());
        assertEquals("COMPLETED", JSON.readTree(endResponse.getBody()).path("status").asText());

        // 5. 事后：用**同一个 sessionId 与同一段转写**质检，问题应与事中命中同源
        JsonNode submitted = post("/api/v1/audit", Map.of(
                "tenantId", TENANT,
                "ruleVersion", ruleVersion,
                "sessions", List.of(Map.of(
                        "sessionId", sessionId,
                        "head60s", THREAT_TEXT,
                        "head120s", THREAT_TEXT,
                        "durationSeconds", 45,
                        "status", "COMPLETED"))));
        JsonNode report = pollUntilFinished(submitted.path("jobId").asText());

        assertEquals("COMPLETED", report.path("state").asText(), "报告: " + report);
        assertEquals(sessionId, report.path("results").get(0).path("sessionId").asText(),
                "质检结果应指向事中那通会话");
        assertEquals(ruleVersion, report.path("ruleVersion").asText(), "质检必须复用提交时的规则版本");
        List<String> auditRuleIds = ruleIds(report);
        assertTrue(auditRuleIds.stream().allMatch(id -> id.startsWith("QA-")),
                "质检只使用 quality 规则集（与事中 RT-* 天然不相交），实际: " + auditRuleIds);
        assertTrue(auditRuleIds.contains("QA-001"),
                "同一段威胁录音缺少身份告知，应命中 QA-001，实际: " + auditRuleIds);
        assertEquals(firstAlert.path("ruleId").asText(), persisted.getRuleId(),
                "推送告警与落库记录必须同一条规则");
    }

    @Test
    void unknownRuleVersionIsRejectedAtSubmissionInsteadOfFailingEverySession() throws Exception {
        ResponseEntity<String> response = rest.postForEntity("/api/v1/audit", Map.of(
                "tenantId", TENANT,
                "ruleVersion", "9.9.9",
                "sessions", List.of(Map.of(
                        "sessionId", "S-E2E-BAD-VERSION",
                        "head60s", "你好",
                        "durationSeconds", 10,
                        "status", "COMPLETED"))), String.class);

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, response.getStatusCode(),
                "未知版本必须在提交期就 422，而不是先 202 再让每一通会话失败");
        assertTrue(response.getBody() != null && response.getBody().contains("9.9.9"),
                "错误信息应回显请求的版本号，便于定位");
    }

    @Test
    void compliantCallHasNoFindings() throws Exception {
        String ruleVersion = post("/api/v1/precheck", Map.of(
                "tenantId", TENANT,
                "caseId", "C-E2E-COMPLIANT",
                "agentId", "A-002",
                "localHour", 10,
                "todayCallCount", 0,
                "inBlacklist", false)).path("ruleVersion").asText();

        JsonNode report = pollUntilFinished(post("/api/v1/audit", Map.of(
                "tenantId", TENANT,
                "ruleVersion", ruleVersion,
                "sessions", List.of(Map.of(
                        "sessionId", "S-E2E-COMPLIANT",
                        "head60s", "您好，我是XX公司委托方的客服，请问您是张先生本人吗？",
                        "head120s", "您好，我是XX公司委托方的客服，请问您是张先生本人吗？确认一下您的身份。",
                        "durationSeconds", 90,
                        "status", "COMPLETED")))).path("jobId").asText());

        assertEquals("COMPLETED", report.path("state").asText());
        assertEquals(0, report.path("findingCount").asInt(), "合规通话不应有问题，报告: " + report);
        assertEquals(0.0, report.path("findingRate").asDouble(), 1e-9);
    }

    // ------------------------------------------------------------------ 工具

    private JsonNode post(String path, Object payload) throws Exception {
        ResponseEntity<String> response = rest.postForEntity(path, payload, String.class);
        assertTrue(response.getStatusCode().is2xxSuccessful(),
                path + " 返回 " + response.getStatusCode() + " body=" + response.getBody());
        return JSON.readTree(response.getBody());
    }

    private List<String> ruleIds(JsonNode report) {
        List<String> ids = new java.util.ArrayList<>();
        for (JsonNode finding : report.path("results").get(0).path("findings")) {
            ids.add(finding.path("ruleId").asText());
        }
        return ids;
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
