package com.aegis.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aegis.domain.model.SessionStatus;
import com.aegis.infrastructure.session.AlertStream;
import com.aegis.infrastructure.session.PublishedAlert;
import com.aegis.infrastructure.session.SessionManager;
import com.aegis.infrastructure.violation.ViolationService;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

/**
 * 会话/事中稽查接口集成测试（真实 Spring 上下文 + 真实 DRL）
 *
 * SSE 的异步语义在 {@link SessionManagerTest} 里用通道替身验证；这里只验证
 * HTTP 层契约：状态码、字段、404/400 语义，以及 SSE 真的进入了 async 模式。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class SessionApiTest {

    private static final String CREATE_BODY = """
            {"tenantId":"demo","caseId":"case-1","agentId":"agent-1"}
            """;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private SessionManager sessionManager;

    @Autowired
    private ViolationService violationService;

    private String createSession() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sessionId").isNotEmpty())
                .andExpect(jsonPath("$.ruleVersion").value("2.3.0"))
                .andExpect(jsonPath("$.startedAt").isNotEmpty())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.sessionId");
    }

    private static String transcriptBody(String speaker, String text) {
        return "{\"speaker\":\"" + speaker + "\",\"text\":\"" + text + "\"}";
    }

    // ---------------------------------------------------------------- 创建

    @Test
    void createsSessionWithFixedRuleVersion() throws Exception {
        createSession();
    }

    @Test
    void rejectsCreateWithoutTenant() throws Exception {
        mockMvc.perform(post("/api/v1/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"caseId\":\"case-1\",\"agentId\":\"agent-1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details.tenantId").isNotEmpty());
    }

    // ---------------------------------------------------------------- 转写注入

    @Test
    void transcriptPublishesAlertAndPersistsViolation() throws Exception {
        String sessionId = createSession();
        RecordingStream stream = new RecordingStream();
        sessionManager.subscribe(sessionId, stream);

        mockMvc.perform(post("/api/v1/sessions/{id}/transcript", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transcriptBody("AGENT", "我明天上门找你。")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(sessionId))
                .andExpect(jsonPath("$.ruleVersion").value("2.3.0"))
                .andExpect(jsonPath("$.windowSeq").value(1))
                .andExpect(jsonPath("$.confirmation").value("NOT_ATTEMPTED"))
                .andExpect(jsonPath("$.alerts[0].ruleId").value("RT-001"))
                .andExpect(jsonPath("$.alerts[0].severity").value("HIGH"))
                .andExpect(jsonPath("$.alerts[0].speaker").value("AGENT"))
                .andExpect(jsonPath("$.alerts[0].violationId").isNotEmpty())
                .andExpect(jsonPath("$.alerts[0].actions[1]").value("FORCE_HANDOFF"))
                // 响应里不应出现通话原文（最小化）
                .andExpect(jsonPath("$.alerts[0].snippet").doesNotExist())
                .andExpect(jsonPath("$.hitRuleIds[0]").value("RT-001"))
                .andExpect(jsonPath("$.hotwordHits[0].pattern").value("上门"));

        assertEquals(1, stream.received.size(), "SSE 订阅者应收到同一批告警");
        assertEquals(1, violationService.findBySession(sessionId).size(), "告警必须落库");
        assertEquals("RT-001", violationService.findBySession(sessionId).get(0).getRuleId());
    }

    @Test
    void duplicateThreatIsNotRepublished() throws Exception {
        String sessionId = createSession();
        String body = transcriptBody("AGENT", "我明天上门找你。");

        mockMvc.perform(post("/api/v1/sessions/{id}/transcript", sessionId)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.alerts.length()").value(1));
        // 第二帧同规则仍在窗口内 -> 去重后不再推送，但命中仍返回
        mockMvc.perform(post("/api/v1/sessions/{id}/transcript", sessionId)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alerts.length()").value(0))
                .andExpect(jsonPath("$.hitRuleIds[0]").value("RT-001"))
                .andExpect(jsonPath("$.windowSeq").value(2));

        assertEquals(1, violationService.findBySession(sessionId).size());
    }

    @Test
    void transcriptOfUnknownSessionIs404() throws Exception {
        mockMvc.perform(post("/api/v1/sessions/{id}/transcript", "01NOTEXIST")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transcriptBody("AGENT", "您好")))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsTranscriptWithoutText() throws Exception {
        String sessionId = createSession();

        mockMvc.perform(post("/api/v1/sessions/{id}/transcript", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"speaker\":\"AGENT\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void unknownSpeakerFailsDeserialization() throws Exception {
        String sessionId = createSession();

        mockMvc.perform(post("/api/v1/sessions/{id}/transcript", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"speaker\":\"ROBOT\",\"text\":\"您好\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_JSON"));
    }

    // ---------------------------------------------------------------- 结束

    @Test
    void endSessionCompletesAndBlocksFurtherFrames() throws Exception {
        String sessionId = createSession();

        mockMvc.perform(post("/api/v1/sessions/{id}/end", sessionId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(sessionId))
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        mockMvc.perform(post("/api/v1/sessions/{id}/transcript", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transcriptBody("AGENT", "您好")))
                .andExpect(status().isNotFound());
    }

    @Test
    void abortedSessionIsReportedAsAborted() throws Exception {
        String sessionId = createSession();

        mockMvc.perform(post("/api/v1/sessions/{id}/end", sessionId).param("aborted", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(SessionStatus.ABORTED.name()));
    }

    // ---------------------------------------------------------------- SSE

    @Test
    void streamDeliversAlertEventBeforeSessionEnd() throws Exception {
        String sessionId = createSession();

        MvcResult streamResult = mockMvc.perform(get("/api/v1/sessions/{id}/stream", sessionId)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted())
                .andExpect(status().isOk())
                .andReturn();

        // 订阅后再注入威胁帧：告警应先落库再写进同一个 SSE 响应
        mockMvc.perform(post("/api/v1/sessions/{id}/transcript", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transcriptBody("AGENT", "我明天上门找你。")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alerts[0].ruleId").value("RT-001"));

        // 会话结束会 complete 掉订阅者，异步响应随之落盘
        sessionManager.end(sessionId, false);

        String body = streamResult.getResponse().getContentAsString();
        assertTrue(body.contains("event:alert"), "SSE 事件名应为 alert，实际: " + body);
        assertTrue(body.contains("RT-001"), "SSE 载荷应包含规则号，实际: " + body);
        assertTrue(body.contains("\"violationId\""), "SSE 载荷应包含可审计的 violationId");
    }

    @Test
    void streamOfUnknownSessionIs404() throws Exception {
        mockMvc.perform(get("/api/v1/sessions/{id}/stream", "01NOTEXIST")
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isNotFound());
    }

    /** 记录型 SSE 替身（HTTP 层的 SSE 编解码由 SseAlertStream 承担，这里只关心风扇出） */
    private static final class RecordingStream implements AlertStream {

        private final List<PublishedAlert> received = new CopyOnWriteArrayList<>();

        @Override
        public void send(PublishedAlert alert) {
            received.add(alert);
        }

        @Override
        public void complete() {
            assertTrue(true);
        }

        @Override
        public void error(Throwable cause) {
            // 测试不需要
        }
    }
}
