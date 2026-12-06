package com.aegis.infrastructure.matcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 文本归一化（L-1）
 *
 * 重点：归一化必须能对抗"插入符号 / 全半角 / 形近 / 同音"这些常见规避，
 * 同时把命中位置精确映回原文，保证告警片段是原文而不是归一化文本。
 */
class TextNormalizerTest {

    @Test
    @DisplayName("插入的符号与空白被丢弃")
    void dropsInsertedSymbolsAndSpaces() {
        assertEquals("威胁", TextNormalizer.normalizeToText("威.胁"));
        assertEquals("威胁", TextNormalizer.normalizeToText("威 胁"));
        assertEquals("威胁", TextNormalizer.normalizeToText("威-_-胁"));
    }

    @Test
    @DisplayName("全角转半角、繁转简")
    void normalizesWidthAndTraditional() {
        assertEquals("ABC", TextNormalizer.normalizeToText("ＡＢＣ"));
        assertEquals("说话", TextNormalizer.normalizeToText("說話"));
    }

    @Test
    @DisplayName("归一化后仍能命中：热词侧与文本侧走同一套规则")
    void normalizationMakesEvasionMatchable() {
        AhoCorasickMatcher matcher = new AhoCorasickMatcher(
                java.util.List.of("威胁"), java.util.List.of());

        assertTrue(matcher.match("威.胁").size() == 1, "插入符号不应绕过词表");
        assertTrue(matcher.match("威 胁").size() == 1);
        // 命中范围按原文计算：包含中间被丢弃的那个符号
        assertEquals(3, matcher.match("威.胁").get(0).length());
    }

    @Test
    @DisplayName("偏移映射回原文，snippet 是原文而不是归一化结果")
    void mapsOffsetsBackToOriginalText() {
        String raw = "他说：威.胁我。";
        AhoCorasickMatcher matcher = new AhoCorasickMatcher(
                java.util.List.of("威胁"), java.util.List.of());

        MatchResult hit = matcher.match(raw).get(0);

        assertEquals("威.胁", hit.snippet(raw));
    }

    @Test
    @DisplayName("纯符号输入退回原文匹配，不产生空指针或越界")
    void symbolOnlyTextIsSafe() {
        AhoCorasickMatcher matcher = new AhoCorasickMatcher(
                java.util.List.of("威胁"), java.util.List.of());

        assertTrue(matcher.match("。，、").isEmpty());
        assertTrue(TextNormalizer.normalize("").text().isEmpty());
        assertTrue(TextNormalizer.normalize(null).text().isEmpty());
    }
}
