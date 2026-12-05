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
}
