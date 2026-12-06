package com.aegis.infrastructure.matcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * AC 自动机行为回归
 *
 * 重点覆盖三类容易回归的行为：
 * 1. **下标语义**：命中位置必须能在原文本上直接 substring（告警要指向"第几个字"）；
 * 2. **语境排除**：只抑制同句内的合法语境，不跨句、不越超长句兜底半径；
 * 3. **字面量语义**：禁语里的正则元字符按普通字符匹配（禁语来自配置，不是正则）。
 */
class AhoCorasickMatcherTest {

    private static AhoCorasickMatcher matcherWithoutDeny(List<String> patterns) {
        return new AhoCorasickMatcher(patterns, List.of());
    }

    @Test
    void matchesMultiplePatternsInOneText() {
        AhoCorasickMatcher matcher = matcherWithoutDeny(List.of("上门", "抓你", "爆通讯录"));
        String text = "你再不还钱我就上门找你，再不还就抓你";

        List<MatchResult> results = matcher.match(text);

        assertEquals(2, results.size());
        assertEquals("上门", results.get(0).pattern());
        assertEquals(7, results.get(0).startPos());
        assertEquals("抓你", results.get(1).pattern());
        assertEquals(16, results.get(1).startPos());
        assertEquals("上门", results.get(0).snippet(text));
    }

    @Test
    void singlePatternHitPointsAtOriginalText() {
        // 任务文档示例文本，"上门" 实际起点为 10（文档里写的 14 有误），此处以原文本为准
        AhoCorasickMatcher matcher = matcherWithoutDeny(List.of("上门", "抓你", "爆通讯录"));
        String text = "你再不还钱我就去你家上门找你";

        List<MatchResult> results = matcher.match(text);

        assertEquals(1, results.size());
        assertEquals("上门", results.get(0).pattern());
        assertEquals(10, results.get(0).startPos());
        assertEquals(12, results.get(0).endPos());
    }

    @Test
    void reportsOverlappingOccurrences() {
        List<MatchResult> results = matcherWithoutDeny(List.of("aa")).match("aaaa");

        assertEquals(List.of(0, 1, 2), results.stream().map(MatchResult::startPos).toList());
    }

    @Test
    void longerPatternWinsOnSameStartPosition() {
        List<MatchResult> results = matcherWithoutDeny(List.of("上门", "上门讨债")).match("他上门讨债");

        assertEquals(List.of("上门讨债", "上门"), results.stream().map(MatchResult::pattern).toList());
        assertEquals(1, results.get(0).startPos());
        assertEquals(5, results.get(0).endPos());
    }

    @Test
    void matchesLatinPatternsCaseInsensitivelyKeepingOriginalPositions() {
        String text = "Please STOP now";

        List<MatchResult> results = matcherWithoutDeny(List.of("stop")).match(text);

        assertEquals(1, results.size());
        assertEquals(7, results.get(0).startPos());
        assertEquals("STOP", results.get(0).snippet(text));
    }

    @Test
    void regexMetacharactersInPatternsAreLiteral() {
        // 归一化（L-1）会丢弃标点，因此 "(pay)" 归一化为 "pay" 后可在连续文本中命中；
        // 纯符号模式 ".*" 只能命中"全是符号"的文本（ASR 标点本身不可靠，故这是可接受取舍）。
        List<MatchResult> results = matcherWithoutDeny(List.of("(pay)")).match("金额.*(pay)");

        assertEquals(List.of("pay"), results.stream().map(MatchResult::pattern).toList());
        // 偏移精确映射回原文中的实际字符（括号被归一化丢弃，不在命中范围内）
        assertEquals("pay", results.get(0).snippet("金额.*(pay)"));
    }

    @Test
    void symbolOnlyPatternStillMatchesSymbolOnlyText() {
        List<MatchResult> results = matcherWithoutDeny(List.of(".*")).match(".*");

        assertEquals(1, results.size());
        assertEquals(".*", results.get(0).pattern());
    }

    @Test
    void suppressesBenignCollocationByDefault() {
        AhoCorasickMatcher matcher = new AhoCorasickMatcher(List.of("上门"));

        // "预约上门服务" 是合法业务用语，默认语境排除后不应告警
        assertTrue(matcher.match("我们可以提供预约上门服务").isEmpty());
        // 关掉语境排除后同样的文本必须命中，证明抑制来自 deny 而不是匹配失败
        assertEquals(1, matcherWithoutDeny(List.of("上门")).match("我们可以提供预约上门服务").size());
    }

    @Test
    void suppressesWhenSpeakerAttributionPresent() {
        AhoCorasickMatcher matcher = new AhoCorasickMatcher(List.of("上门"));

        assertTrue(matcher.match("客户说：你再不还我就上门找你").isEmpty());
        assertEquals(1, matcher.match("你再不还我就上门找你").size());
    }

    @Test
    void contextDenyOnlyAppliesWithinTheSameSentence() {
        AhoCorasickMatcher matcher = new AhoCorasickMatcher(List.of("上门"));

        // "客户说" 在上一句，本句是坐席自己的表述 -> 必须命中
        assertEquals(1, matcher.match("客户说他明天来。你再不还我就上门找你").size());
    }

    @Test
    void longSentenceDenyOutsideRadiusDoesNotSuppress() {
        AhoCorasickMatcher matcher = new AhoCorasickMatcher(List.of("上门"));
        String farAway = "客户说" + "啊".repeat(200) + "我上门找你";
        String nearBy = "客户说" + "啊".repeat(10) + "我上门找你";

        // 超长句无句读符：语境只看命中前后各 40 字，远处的 "客户说" 不抑制
        assertEquals(1, matcher.match(farAway).size());
        // 邻近的 "客户说" 仍需抑制
        assertTrue(matcher.match(nearBy).isEmpty());
    }

    @Test
    void returnsEmptyForBlankOrIrrelevantText() {
        AhoCorasickMatcher matcher = matcherWithoutDeny(List.of("上门"));

        assertTrue(matcher.match("").isEmpty());
        assertTrue(matcher.match("今天天气不错").isEmpty());
    }

    @Test
    void deduplicatesRepeatedPatterns() {
        AhoCorasickMatcher matcher = matcherWithoutDeny(List.of("上门", "上门"));

        assertEquals(1, matcher.patternCount());
        assertEquals(1, matcher.match("他上门了").size());
    }

    @Test
    void rejectsInvalidConstructionArguments() {
        assertThrows(NullPointerException.class, () -> new AhoCorasickMatcher(null));
        assertThrows(IllegalArgumentException.class, () -> new AhoCorasickMatcher(List.of()));
        assertThrows(IllegalArgumentException.class, () -> new AhoCorasickMatcher(List.of("上门", " ")));
        assertThrows(NullPointerException.class, () -> new AhoCorasickMatcher(List.of("上门"), null));
    }

    @Test
    void rejectsNullPatternElement() {
        // List.of 不允许 null 元素，只能用可空集合触达该分支
        List<String> patterns = new ArrayList<>();
        patterns.add("上门");
        patterns.add(null);

        assertThrows(IllegalArgumentException.class, () -> new AhoCorasickMatcher(patterns));
    }

    @Test
    void rejectsNullText() {
        AhoCorasickMatcher matcher = matcherWithoutDeny(List.of("上门"));

        assertThrows(NullPointerException.class, () -> matcher.match(null));
    }

    @Test
    void exposesContextDenyConfiguration() {
        AhoCorasickMatcher matcher = matcherWithoutDeny(List.of("上门"));

        assertTrue(matcher.denyContexts().isEmpty());
        assertEquals(1, matcher.patternCount());
        assertFalse(AhoCorasickMatcher.DEFAULT_CONTEXT_DENY.isEmpty());
        assertTrue(new AhoCorasickMatcher(List.of("上门")).denyContexts()
                .containsAll(AhoCorasickMatcher.DEFAULT_CONTEXT_DENY));
    }

    @Test
    void scansTwoHundredPatternsOverOneThousandCharsWithinBudget() {
        List<String> patterns = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            patterns.add("违禁词" + i);
        }
        patterns.add("上门");

        StringBuilder text = new StringBuilder();
        while (text.length() < 1000) {
            text.append("今天天气不错我们先聊还款计划。");
        }
        text.append("你再不还我就上门找你");
        String sample = text.toString();

        long buildStart = System.nanoTime();
        AhoCorasickMatcher matcher = new AhoCorasickMatcher(patterns);
        long buildNanos = System.nanoTime() - buildStart;

        for (int i = 0; i < 500; i++) {
            matcher.match(sample);  // JIT 预热，避免把编译开销算进扫描耗时
        }
        // 取 5 次中的最快值：CI 上偶发 GC/安全点暂停会让单次采样失真，最小值才反映算法成本
        long scanNanos = Long.MAX_VALUE;
        List<MatchResult> hits = List.of();
        for (int i = 0; i < 5; i++) {
            long scanStart = System.nanoTime();
            hits = matcher.match(sample);
            scanNanos = Math.min(scanNanos, System.nanoTime() - scanStart);
        }

        assertEquals(1, hits.size());
        assertTrue(buildNanos < 100_000_000L, "构建 200 条模式应 < 100ms，实测 " + buildNanos / 1_000_000 + "ms");
        assertTrue(scanNanos < 10_000_000L, "扫描 1000 字应 < 10ms，实测 " + scanNanos / 1_000_000 + "ms");
    }
}
