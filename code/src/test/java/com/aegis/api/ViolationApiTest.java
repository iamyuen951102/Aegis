package com.aegis.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aegis.infrastructure.violation.ViolationEntity;
import com.aegis.infrastructure.violation.ViolationRepository;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 违规/审计查询接口（M-08 返工）
 *
 * 认证在 mode=off 下关闭，本类聚焦查询契约与脱敏；租户越权由 SecurityApiKeyTest 覆盖。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ViolationApiTest {

    private static final String TENANT = "tenant-violation";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ViolationRepository repository;

    @BeforeEach
    void seed() {
        repository.deleteAll();
        repository.save(new ViolationEntity(
                "01VIOLATION000000000000001", "01SESSION0000000000000001", TENANT, "C-1",
                "RT-001", "HIGH", "威胁话术", "自律公约 第7条", "ALERT,FORCE_HANDOFF",
                "AGENT", 3L, "我手上有五…可以借给你", Instant.parse("2026-12-05T10:00:00Z")));
        repository.save(new ViolationEntity(
                "01VIOLATION000000000000002", "01SESSION0000000000000002", TENANT, "C-2",
                "RT-002", "MEDIUM", "身份冒充", null, "ALERT",
                "CUSTOMER", 5L, null, Instant.parse("2026-12-05T11:00:00Z")));
    }

    @Test
    void findByIdReturnsMaskedView() throws Exception {
        mockMvc.perform(get("/api/v1/violations/01VIOLATION000000000000001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(TENANT))
                .andExpect(jsonPath("$.ruleId").value("RT-001"))
                .andExpect(jsonPath("$.actions[0]").value("ALERT"))
                .andExpect(jsonPath("$.snippet").value("我手上有五…可以借给你"));
    }

    @Test
    void unknownViolationIs404() throws Exception {
        mockMvc.perform(get("/api/v1/violations/01NOTEXIST"))
                .andExpect(status().isNotFound());
    }

    @Test
    void searchesByTenantAndCaseInDescendingTimeOrder() throws Exception {
        mockMvc.perform(get("/api/v1/violations").param("tenantId", TENANT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].violationId").value("01VIOLATION000000000000002"))
                .andExpect(jsonPath("$.items[1].violationId").value("01VIOLATION000000000000001"));

        mockMvc.perform(get("/api/v1/violations")
                        .param("tenantId", TENANT).param("caseId", "C-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].caseId").value("C-1"));
    }

    @Test
    void rejectsInvalidRangeAndOversizedPage() throws Exception {
        mockMvc.perform(get("/api/v1/violations")
                        .param("tenantId", TENANT)
                        .param("from", "2026-12-06T00:00:00Z")
                        .param("to", "2026-12-05T00:00:00Z"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/violations")
                        .param("tenantId", TENANT).param("size", "1000"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
}
