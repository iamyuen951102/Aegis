package com.aegis.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 事后质检接口集成测试（真实 Spring 上下文 + 真实 DRL + 虚拟线程执行器）
 *
 * 提交是异步的，因此查询用例要轮询；这里给了 5 秒上限，够跑完几十通会话。
 */
@SpringBootTest
@AutoConfigureMockMvc
class AuditApiTest {

    private static final String SUBMIT_BODY = """
            {"tenantId":"demo","sessions":[
              {"sessionId":"s-1","head60s":"你欠的钱什么时候还","head120s":"你欠的钱什么时候还",
               "durationSeconds":20,"status":"COMPLETED"},
              {"sessionId":"s-2","head60s":"我是XX公司的客服，请问您是张三先生吗",
               "head120s":"我是XX公司的客服，请问您是张三先生吗","durationSeconds":60,"status":"COMPLETED"}
            ]}
            """;

    @Autowired
    private MockMvc mockMvc;

    private String submit(String body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/audit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobId").isNotEmpty())
                .andExpect(jsonPath("$.total").value(2))
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.jobId");
    }

    private String awaitCompleted(String jobId) throws Exception {
        String state = null;
        for (int i = 0; i < 100; i++) {
            MvcResult result = mockMvc.perform(get("/api/v1/audit/{jobId}", jobId))
                    .andExpect(status().isOk())
                    .andReturn();
            String responseBody = result.getResponse().getContentAsString();
            state = JsonPath.read(responseBody, "$.state");
            if ("COMPLETED".equals(state) || "FAILED".equals(state)) {
                return responseBody;
            }
            TimeUnit.MILLISECONDS.sleep(50);
        }
        throw new AssertionError("质检任务未在超时内完成，最后状态：" + state);
    }

    @Test
    void auditReportCoversFindingsAndPassedSessions() throws Exception {
        String jobId = submit(SUBMIT_BODY);

        String body = awaitCompleted(jobId);

        // s-1：未表明身份 + 未核实身份 + 通话过短；s-2：合规
        assertEquals(2, (Integer) JsonPath.read(body, "$.processed"));
        assertEquals(0, (Integer) JsonPath.read(body, "$.failed"));
        assertEquals(1, (Integer) JsonPath.read(body, "$.sessionsWithFindings"));
        assertEquals(3, (Integer) JsonPath.read(body, "$.findingCount"));
        assertEquals(0.5, (Double) JsonPath.read(body, "$.findingRate"), 0.0001);
        assertEquals("s-1", JsonPath.read(body, "$.results[0].sessionId"));
        assertEquals("QA-001", JsonPath.read(body, "$.results[0].findings[0].ruleId"));
        assertEquals(true, JsonPath.read(body, "$.results[1].passed"));
        assertEquals("AUDIT_ONLY", JsonPath.read(body, "$.results[0].findings[0].actions[0]"));
        assertEquals("2.3.0", JsonPath.read(body, "$.ruleVersion"));
    }

    @Test
    void rejectsMissingDuration() throws Exception {
        String body = """
                {"tenantId":"demo","sessions":[
                  {"sessionId":"s-1","status":"COMPLETED"}
                ]}
                """;

        mockMvc.perform(post("/api/v1/audit").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details['sessions[0].durationSeconds']").isNotEmpty());
    }

    @Test
    void rejectsEmptySessions() throws Exception {
        mockMvc.perform(post("/api/v1/audit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenantId\":\"demo\",\"sessions\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void rejectsNegativeDurationAtApiBoundary() throws Exception {
        String body = """
                {"tenantId":"demo","sessions":[
                  {"sessionId":"s-1","durationSeconds":-1,"status":"COMPLETED"}
                ]}
                """;

        mockMvc.perform(post("/api/v1/audit").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unknownJobIs404() throws Exception {
        mockMvc.perform(get("/api/v1/audit/{jobId}", "01NOTEXIST"))
                .andExpect(status().isNotFound());
    }

    @Test
    void unknownRuleVersionIsRejectedAtSubmit() throws Exception {
        String body = """
                {"tenantId":"demo","ruleVersion":"9.9.9","sessions":[
                  {"sessionId":"s-1","durationSeconds":60,"status":"COMPLETED"}
                ]}
                """;

        // 未知版本属于提交期配置错误：422 而不是 202 + 逐通会话失败
        mockMvc.perform(post("/api/v1/audit")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("RULE_STATE_INVALID"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("9.9.9")));
    }
}
