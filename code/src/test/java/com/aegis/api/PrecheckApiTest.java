package com.aegis.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 事前闸门接口集成测试（真实 Spring 上下文 + 真实 Drools 规则）
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional  // 让接口产生的 decision/outbox 行随测试回滚，避免污染其他用例的计数断言
class PrecheckApiTest {

    private static final String BLOCK_BODY = """
            {"tenantId":"demo","caseId":"case-1","agentId":"agent-1",
             "localHour":22,"todayCallCount":0}
            """;

    @Autowired
    private MockMvc mockMvc;

    @Test
    void blocksOutsideWindowWithRuleHits() throws Exception {
        mockMvc.perform(post("/api/v1/precheck")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BLOCK_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("BLOCK"))
                .andExpect(jsonPath("$.ruleVersion").value("2.3.0"))
                .andExpect(jsonPath("$.decisionId").isNotEmpty())
                .andExpect(jsonPath("$.hits[0].ruleId").value("PC-001"))
                .andExpect(jsonPath("$.hits[0].severity").value("BLOCK"))
                .andExpect(jsonPath("$.hits[0].actions[0]").value("BLOCK"));
    }

    @Test
    void passesInsideWindow() throws Exception {
        String body = """
                {"tenantId":"demo","caseId":"case-1","localHour":12,
                 "todayCallCount":0}
                """;

        mockMvc.perform(post("/api/v1/precheck")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("PASS"))
                .andExpect(jsonPath("$.hits").isEmpty());
    }

    @Test
    void rejectsInvalidHourWithFieldDetails() throws Exception {
        String body = """
                {"tenantId":"demo","caseId":"case-1","localHour":99,
                 "todayCallCount":0}
                """;

        mockMvc.perform(post("/api/v1/precheck")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details.localHour").isNotEmpty());
    }

    @Test
    void rejectsBlankTenant() throws Exception {
        String body = """
                {"tenantId":"  ","caseId":"case-1","localHour":12,
                 "todayCallCount":0}
                """;

        mockMvc.perform(post("/api/v1/precheck")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.tenantId").isNotEmpty());
    }

    @Test
    void rejectsMissingRequiredNumbers() throws Exception {
        // 缺 localHour/todayCallCount 必须 400，不能被 Jackson 默认成 0 后放行
        String body = """
                {"tenantId":"demo","caseId":"case-1"}
                """;

        mockMvc.perform(post("/api/v1/precheck")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.localHour").value("localHour is required"))
                .andExpect(jsonPath("$.details.todayCallCount").value("todayCallCount is required"));
    }

    @Test
    void rejectsMalformedJson() throws Exception {
        mockMvc.perform(post("/api/v1/precheck")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenantId\":\"demo\","))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_JSON"));
    }

    @Test
    void rejectsUnsupportedMediaType() throws Exception {
        mockMvc.perform(post("/api/v1/precheck")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("tenantId=demo"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test
    void unknownPathReturns404Not500() throws Exception {
        mockMvc.perform(post("/api/v1/no-such-endpoint")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void unknownRuleVersionReturns422() throws Exception {
        String body = """
                {"tenantId":"demo","caseId":"case-1","localHour":22,
                 "todayCallCount":0,"ruleVersion":"9.9.9"}
                """;

        mockMvc.perform(post("/api/v1/precheck")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("RULE_STATE_INVALID"));
    }

    @Test
    void clientSuppliedBlacklistFlagIsIgnored() throws Exception {
        // H-05：调用方自报 inBlacklist 不再进入判定，黑名单只能来自服务端缓存
        String body = """
                {"tenantId":"demo","caseId":"case-1","localHour":12,
                 "todayCallCount":0,"inBlacklist":true}
                """;

        mockMvc.perform(post("/api/v1/precheck")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("PASS"));
    }

    @Test
    void cooldownReleaseWithoutRedisReturns503() throws Exception {
        // 未部署 Redis：不假装释放成功（M-05 返工的补偿入口也要守这个契约）
        mockMvc.perform(delete("/api/v1/cooldown/demo").param("phone", "13800000000"))
                .andExpect(status().isServiceUnavailable());
    }
}
