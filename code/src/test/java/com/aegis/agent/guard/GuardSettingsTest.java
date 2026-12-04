package com.aegis.agent.guard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 稽查配置校验：错误配置必须在启动期炸掉，而不是在呼叫链路上
 */
class GuardSettingsTest {

    @Test
    void parsesCommaSeparatedHotwordsWithDedupAndTrim() {
        List<String> hotwords = GuardSettings.parseHotwords(" 上门 , 抓你 ,上门, ");

        assertEquals(List.of("上门", "抓你"), hotwords);
    }

    @Test
    void emptyHotwordCsvYieldsNoPatterns() {
        assertTrue(GuardSettings.parseHotwords("  ").isEmpty());
        assertTrue(GuardSettings.parseHotwords(null).isEmpty());
        assertTrue(new GuardSettings(200, 2, 5, Duration.ofSeconds(3), List.of(), 100, 500)
                .hotwords().isEmpty());
    }

    @Test
    void defaultsMatchDocumentedBudgets() {
        GuardSettings settings = GuardSettings.defaults();

        assertEquals(200, settings.windowChars());
        assertEquals(2, settings.windowSentences());
        assertEquals(5, settings.llmBudgetPerSession());
        assertEquals(Duration.ofSeconds(3), settings.llmTimeout());
        assertEquals(500, settings.maxLatencyMs());
        assertTrue(settings.hotwords().contains("上门"));
    }

    @Test
    void rejectsInvalidValues() {
        Duration ok = Duration.ofSeconds(3);
        assertThrows(IllegalArgumentException.class,
                () -> new GuardSettings(0, 2, 5, ok, List.of("上门"), 100, 500));
        assertThrows(IllegalArgumentException.class,
                () -> new GuardSettings(200, 0, 5, ok, List.of("上门"), 100, 500));
        assertThrows(IllegalArgumentException.class,
                () -> new GuardSettings(200, 2, -1, ok, List.of("上门"), 100, 500));
        assertThrows(IllegalArgumentException.class,
                () -> new GuardSettings(200, 2, 5, Duration.ZERO, List.of("上门"), 100, 500));
        assertThrows(IllegalArgumentException.class,
                () -> new GuardSettings(200, 2, 5, ok, List.of("上门"), 0, 500));
        assertThrows(IllegalArgumentException.class,
                () -> new GuardSettings(200, 2, 5, ok, List.of("上门"), 100, 0));
    }
}
