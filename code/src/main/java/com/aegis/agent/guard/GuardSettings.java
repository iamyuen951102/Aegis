package com.aegis.agent.guard;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 事中稽查配置（{@code aegis.agent.guard.*}）
 *
 * 默认值与 {@code application.yml} 保持一致；构造期做 fail-fast 校验，
 * 避免"窗口 0 字"或"LLM 预算 -1"这类配置错误在呼叫链路上才暴露。
 */
@Component
public class GuardSettings {

    private final int windowChars;
    private final int windowSentences;
    private final int llmBudgetPerSession;
    private final Duration llmTimeout;
    private final List<String> hotwords;
    private final int maxSessions;
    private final long maxLatencyMs;

    @Autowired
    public GuardSettings(
            @Value("${aegis.agent.guard.window-size:200}") int windowChars,
            @Value("${aegis.agent.guard.window-sentences:2}") int windowSentences,
            @Value("${aegis.agent.guard.llm-budget-per-session:5}") int llmBudgetPerSession,
            @Value("${aegis.agent.guard.llm-timeout-seconds:3}") long llmTimeoutSeconds,
            @Value("${aegis.agent.guard.hotwords:上门,抓你,爆通讯录,找你家人,让你坐牢,起诉你}") String hotwordsCsv,
            @Value("${aegis.agent.guard.max-sessions:5000}") int maxSessions,
            @Value("${aegis.agent.guard.max-latency-ms:500}") long maxLatencyMs) {
        this(windowChars, windowSentences, llmBudgetPerSession, Duration.ofSeconds(llmTimeoutSeconds),
                parseHotwords(hotwordsCsv), maxSessions, maxLatencyMs);
    }

    /** 完整构造（测试与自定义装配用） */
    public GuardSettings(
            int windowChars,
            int windowSentences,
            int llmBudgetPerSession,
            Duration llmTimeout,
            List<String> hotwords,
            int maxSessions,
            long maxLatencyMs) {
        if (windowChars <= 0) {
            throw new IllegalArgumentException("window-size must be positive");
        }
        if (windowSentences <= 0) {
            throw new IllegalArgumentException("window-sentences must be positive");
        }
        if (llmBudgetPerSession < 0) {
            throw new IllegalArgumentException("llm-budget-per-session cannot be negative");
        }
        if (llmTimeout == null || llmTimeout.isZero() || llmTimeout.isNegative()) {
            throw new IllegalArgumentException("llm-timeout must be positive");
        }
        if (maxSessions <= 0) {
            throw new IllegalArgumentException("max-sessions must be positive");
        }
        if (maxLatencyMs <= 0) {
            throw new IllegalArgumentException("max-latency-ms must be positive");
        }
        this.windowChars = windowChars;
        this.windowSentences = windowSentences;
        this.llmBudgetPerSession = llmBudgetPerSession;
        this.llmTimeout = llmTimeout;
        this.hotwords = List.copyOf(hotwords == null ? List.of() : hotwords);
        this.maxSessions = maxSessions;
        this.maxLatencyMs = maxLatencyMs;
    }

    /** 文档默认值（200 字 + 2 句、预算 5 次、超时 3s） */
    public static GuardSettings defaults() {
        return new GuardSettings(200, 2, 5, Duration.ofSeconds(3),
                parseHotwords("上门,抓你,爆通讯录,找你家人,让你坐牢,起诉你"), 5000, 500);
    }

    public int windowChars() {
        return windowChars;
    }

    public int windowSentences() {
        return windowSentences;
    }

    public int llmBudgetPerSession() {
        return llmBudgetPerSession;
    }

    public Duration llmTimeout() {
        return llmTimeout;
    }

    /** 禁语词表（AC 初筛定位用，判定仍由 DRL 负责） */
    public List<String> hotwords() {
        return hotwords;
    }

    public int maxSessions() {
        return maxSessions;
    }

    /** 单帧稽查延迟预算（超预算只告警日志，不抛异常：稽查失败不能中断通话） */
    public long maxLatencyMs() {
        return maxLatencyMs;
    }

    /**
     * 解析逗号分隔的禁语词表（去空白、去重、保序）
     *
     * 从 {@code application.yml} 的 {@code hotwords} 读入；公开为静态方法便于直接单测解析规则。
     */
    public static List<String> parseHotwords(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        LinkedHashSet<String> words = new LinkedHashSet<>();
        for (String word : csv.split(",")) {
            String trimmed = word.trim();
            if (!trimmed.isEmpty()) {
                words.add(trimmed);
            }
        }
        return List.copyOf(new ArrayList<>(words));
    }
}
