package com.aegis.infrastructure.violation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.agent.guard.GuardAlert;
import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.Severity;
import com.aegis.domain.model.Speaker;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/**
 * 告警落库：字段完整、片段脱敏、与推送一一对应
 */
@SpringBootTest
@Transactional
class ViolationServiceTest {

    @Autowired
    private ViolationService violationService;

    private static GuardAlert alert(String snippet, long windowSeq) {
        return new GuardAlert("RT-001", Severity.HIGH, "检测到威胁性表述，已强制转人工",
                "催收行为禁止性规定", List.of(Action.ALERT, Action.FORCE_HANDOFF),
                Speaker.AGENT, windowSeq, snippet);
    }

    @Test
    void persistsAlertWithMaskedSnippet() {
        String longSnippet = "你再不还钱我就上门找你并且联系你的家人";
        assertTrue(longSnippet.length() > 12);

        List<String> ids = violationService.record("tenant-a", "case-1", "session-1",
                List.of(alert(longSnippet, 7)));

        assertEquals(1, ids.size());
        List<ViolationEntity> stored = violationService.findBySession("session-1");
        assertEquals(1, stored.size());
        ViolationEntity entity = stored.get(0);
        assertEquals(ids.get(0), entity.getViolationId());
        assertEquals("tenant-a", entity.getTenantId());
        assertEquals("case-1", entity.getCaseId());
        assertEquals("RT-001", entity.getRuleId());
        assertEquals("HIGH", entity.getSeverity());
        assertEquals("ALERT,FORCE_HANDOFF", entity.getActions());
        assertEquals("AGENT", entity.getSpeaker());
        assertEquals(7, entity.getWindowSeq());
        assertEquals("你再不还钱我就上…并且联系你的家人", entity.getSnippet(), "片段必须脱敏后入库");
        assertNotNull(entity.getOccurredAt());
    }

    @Test
    void shortSnippetIsKeptVerbatim() {
        violationService.record("tenant-a", "case-1", "session-2", List.of(alert("抓你", 1)));

        assertEquals("抓你", violationService.findBySession("session-2").get(0).getSnippet());
    }

    @Test
    void emptyAlertListRecordsNothing() {
        assertTrue(violationService.record("tenant-a", "case-1", "session-3", List.of()).isEmpty());
        assertTrue(violationService.findBySession("session-3").isEmpty());
    }
}
