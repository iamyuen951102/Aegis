package com.aegis.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import com.aegis.infrastructure.admin.PrecheckLimitsEntity;
import com.aegis.infrastructure.admin.PrecheckLimitsRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * API Key 认证与租户边界（H-01）
 *
 * 独立上下文（mode=api-key）：验证 401/403、管理端 ADMIN 角色、租户越权拦截。
 */
@SpringBootTest(properties = {
        "aegis.security.mode=api-key",
        "aegis.security.api-keys[0].name=admin",
        "aegis.security.api-keys[0].key=admin-secret",
        "aegis.security.api-keys[0].role=ADMIN",
        "aegis.security.api-keys[0].tenants[0]=*",
        "aegis.security.api-keys[1].name=agent-a",
        "aegis.security.api-keys[1].key=agent-secret",
        "aegis.security.api-keys[1].role=AGENT",
        "aegis.security.api-keys[1].tenants[0]=tenant-a"
})
@AutoConfigureMockMvc
@Transactional
class SecurityApiKeyTest {

    private static final String AGENT_KEY = "agent-secret";
    private static final String ADMIN_KEY = "admin-secret";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PrecheckLimitsRepository limitsRepository;

    @Autowired
    private com.aegis.infrastructure.violation.ViolationRepository violationRepository;

    private static String precheckBody(String tenantId) {
        return """
                {"tenantId":"%s","caseId":"case-1","localHour":12,"todayCallCount":0}
                """.formatted(tenantId);
    }

    @Test
    void protectedEndpointRejectsMissingKey() throws Exception {
        mockMvc.perform(post("/api/v1/precheck")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(precheckBody("tenant-a")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void protectedEndpointRejectsWrongKey() throws Exception {
        mockMvc.perform(post("/api/v1/precheck")
                        .header(ApiKeyAuthenticationFilter.HEADER, "not-a-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(precheckBody("tenant-a")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void scopedAgentKeyCanAccessOwnTenant() throws Exception {
        mockMvc.perform(post("/api/v1/precheck")
                        .header(ApiKeyAuthenticationFilter.HEADER, AGENT_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(precheckBody("tenant-a")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("PASS"));
    }

    @Test
    void scopedAgentKeyCannotActAsAnotherTenant() throws Exception {
        mockMvc.perform(post("/api/v1/precheck")
                        .header(ApiKeyAuthenticationFilter.HEADER, AGENT_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(precheckBody("tenant-b")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("tenant not allowed")));
    }

    @Test
    void adminEndpointRequiresAdminRole() throws Exception {
        mockMvc.perform(get("/api/v1/admin/limits")
                        .header(ApiKeyAuthenticationFilter.HEADER, AGENT_KEY))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/admin/limits")
                        .header(ApiKeyAuthenticationFilter.HEADER, ADMIN_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phoneDaily").exists());
    }

    @Test
    void healthProbeStaysPublic() throws Exception {
        mockMvc.perform(get("/api/v1/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void auditReplayIsAdminOnly() throws Exception {
        String body = """
                {"tenantId":"tenant-a","ruleVersion":"2.3.0","sessions":[
                  {"sessionId":"S-REPLAY","durationSeconds":60,"status":"COMPLETED"}
                ]}
                """;

        mockMvc.perform(post("/api/v1/admin/audit/replay")
                        .header(ApiKeyAuthenticationFilter.HEADER, AGENT_KEY)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/admin/audit/replay")
                        .header(ApiKeyAuthenticationFilter.HEADER, ADMIN_KEY)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted());
    }

    @Test
    void limitsUpdateRecordsAuthenticatedOperatorNotClientClaim() throws Exception {
        String body = """
                {"caseDaily":3,"caseWindowHours":3,"caseWindowLimit":2,
                 "phoneDaily":2,"phoneWindowHours":3,"phoneWindowLimit":1,"phoneMinIntervalMinutes":120,
                 "agentDaily":60,"agentWindowHours":1,"agentWindowLimit":12,
                 "zone":"Asia/Shanghai","failClosedOnError":true}
                """;

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/v1/admin/limits")
                        .header(ApiKeyAuthenticationFilter.HEADER, ADMIN_KEY)
                        .header("X-Operator", "伪造-运营")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());

        PrecheckLimitsEntity entity = limitsRepository
                .findById(PrecheckLimitsEntity.SINGLETON_ID).orElseThrow();
        org.junit.jupiter.api.Assertions.assertEquals("admin", entity.getUpdatedBy(),
                "审计操作者必须取认证主体，不能信任 X-Operator");
    }

    @Test
    void violationQueriesAreTenantScoped() throws Exception {
        violationRepository.save(new com.aegis.infrastructure.violation.ViolationEntity(
                "01VIOLATIONTENANTB00000001", "01SESSION0000000000000003", "tenant-b", "C-B",
                "RT-001", "HIGH", "message", null, "ALERT", "AGENT", 1L, null,
                java.time.Instant.now()));

        mockMvc.perform(get("/api/v1/violations").param("tenantId", "tenant-b")
                        .header(ApiKeyAuthenticationFilter.HEADER, AGENT_KEY))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/violations").param("tenantId", "tenant-a")
                        .header(ApiKeyAuthenticationFilter.HEADER, AGENT_KEY))
                .andExpect(status().isOk());

        // 单条查询按记录所属租户校验：tenant-a 的凭证不能读 tenant-b 的记录
        mockMvc.perform(get("/api/v1/violations/01VIOLATIONTENANTB00000001")
                        .header(ApiKeyAuthenticationFilter.HEADER, AGENT_KEY))
                .andExpect(status().isForbidden());
    }

    @Test
    void bearerTokenIsAcceptedForPrometheusStyleClients() throws Exception {
        mockMvc.perform(post("/api/v1/precheck")
                        .header("Authorization", "Bearer " + AGENT_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(precheckBody("tenant-a")))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/precheck")
                        .header("Authorization", "Bearer wrong")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(precheckBody("tenant-a")))
                .andExpect(status().isUnauthorized());
    }
}
