package com.aegis.infrastructure.window;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/**
 * 事中稽查滑动窗口缓冲区
 *
 * 职责：把逐帧注入的转写文本拼成"最近 maxChars 字 + 最近 maxSentences 句"的窗口，
 * 供 {@code WindowFact} 判定与 SSE 告警定位使用。
 *
 * 为什么按**句子**而不是按字符环：
 * 1. 语境排除（contextDeny）需要句边界 —— "客户说" 只应抑制同句内的命中；
 * 2. 窗口截断若落在句子中间，会把"我上门" 截成 "门"，既漏报又可能造出新的假词；
 * 3. 句子数量是业务可解释的口径（"最近 2 句"），字符数是硬预算（"200 字"）。
 * 因此用「已完结句子的双端队列 + 未完结半句」实现窗口，效果等价于环形缓冲区，
 * 但保留了句边界语义。
 *
 * 两条约束同时生效：
 * - 句数：超过 {@code maxSentences} 即从最旧句子开始丢弃；未完结的半句同样计入句数预算；
 * - 字符：快照总长不超过 {@code maxChars}，从最旧内容开始截断；
 *   但**最新的一段内容始终保留**（哪怕它本身就超预算），否则窗口会变成空串，
 *   稽查将对着空文本判定。
 *
 * 线程安全：方法级 {@code synchronized}。同一会话的 transcript 注入（HTTP 线程）
 * 与 SSE 订阅侧的快照读取可能并发，窗口本身很小，锁开销可忽略。
 *
 * 接线：本类在 Task-5.1 中由 GuardAgent 按会话创建并写入 {@code WindowFact}
 * （当前为独立基础设施交付，尚无调用方）。
 */
public final class SlidingWindowBuffer {

    /** 默认字符预算：最近 200 字 */
    public static final int DEFAULT_MAX_CHARS = 200;

    /** 默认句数预算：最近 2 句 */
    public static final int DEFAULT_MAX_SENTENCES = 2;

    /** 句读符：出现即视为一句完结（不把英文句点 '.' 计入，避免切碎 "3.5万元"） */
    private static final char[] TERMINATORS = {'。', '！', '？', '；', '!', '?', ';', '\n', '\r'};

    private final int maxChars;
    private final int maxSentences;

    /** 已完结句子，最旧在前 */
    private final Deque<String> sentences = new ArrayDeque<>();
    /** 尚未遇到句读符的半句 */
    private final StringBuilder pending = new StringBuilder();

    private long appendSeq;

    /** 默认窗口：200 字 + 2 句（与 {@code aegis.agent.guard.window-*} 默认值一致） */
    public SlidingWindowBuffer() {
        this(DEFAULT_MAX_CHARS, DEFAULT_MAX_SENTENCES);
    }

    /**
     * @param maxChars     字符预算（&gt; 0）
     * @param maxSentences 句数预算（&gt; 0）
     */
    public SlidingWindowBuffer(int maxChars, int maxSentences) {
        if (maxChars <= 0) {
            throw new IllegalArgumentException("maxChars must be positive");
        }
        if (maxSentences <= 0) {
            throw new IllegalArgumentException("maxSentences must be positive");
        }
        this.maxChars = maxChars;
        this.maxSentences = maxSentences;
    }

    /**
     * 追加一段转写文本（可以含多句，也可以是半句）
     *
     * 空白片段直接忽略（不推进 {@code appendSeq}），避免空帧把窗口序号推快。
     */
    public synchronized void append(String fragment) {
        Objects.requireNonNull(fragment, "fragment cannot be null");
        if (fragment.isBlank()) {
            return;
        }
        appendSeq++;
        for (int i = 0; i < fragment.length(); i++) {
            char c = fragment.charAt(i);
            pending.append(c);
            if (isTerminator(c)) {
                completeSentence();
            }
        }
        trimPending();
    }

    /**
     * 原子地追加一段转写并返回窗口视图（推荐入口）
     *
     * 与分开调用 {@code append -> getSnapshot -> appendSeq} 的区别：本方法在同一临界区内完成
     * 追加与读取，并发注入同一会话时不会拿到“快照含新帧、序号还是旧帧”的杂交视图。
     */
    public synchronized WindowFrame appendAndSnapshot(String fragment) {
        append(fragment);
        return new WindowFrame(getSnapshot(), sentences(), appendSeq());
    }

    /**
     * 窗口快照：已完结句子 + 未完结半句，按时间顺序拼接
     *
     * 总长不超过 {@code maxChars}；最新一段内容无论多长都会保留。
     */
    public synchronized String getSnapshot() {
        List<String> parts = windowParts();
        Deque<String> kept = new ArrayDeque<>();
        int budget = maxChars;
        for (int i = parts.size() - 1; i >= 0; i--) {
            String part = parts.get(i);
            if (!kept.isEmpty() && part.length() > budget) {
                break;
            }
            kept.addFirst(part);
            budget -= part.length();
        }
        return String.join("", kept);
    }

    /**
     * 窗口内的句子列表（最后一项可能是未完结的半句）
     *
     * 对应 {@code WindowFact.sentences}：语境排除按句判断时使用。
     */
    public synchronized List<String> sentences() {
        return List.copyOf(windowParts());
    }

    /** 已追加次数（对应 {@code WindowFact.windowSeq}，每次非空 append 自增） */
    public synchronized long appendSeq() {
        return appendSeq;
    }

    /** 当前快照字符数（指标/日志用） */
    public synchronized int size() {
        return getSnapshot().length();
    }

    /** 是否还没有任何内容（半句也算有内容） */
    public synchronized boolean isEmpty() {
        return sentences.isEmpty() && pending.isEmpty();
    }

    /** 会话结束/复用时清空窗口并归零序号 */
    public synchronized void reset() {
        sentences.clear();
        pending.setLength(0);
        appendSeq = 0;
    }

    // ---------------------------------------------------------------- 内部

    private void completeSentence() {
        String sentence = pending.toString();
        pending.setLength(0);
        if (sentence.isBlank()) {
            return;
        }
        // 单句本身就超预算时保留尾部：窗口是"最近的内容"，不是"最完整的内容"
        sentences.addLast(sentence.length() > maxChars
                ? sentence.substring(sentence.length() - maxChars)
                : sentence);
        while (sentences.size() > maxSentences) {
            sentences.removeFirst();
        }
    }

    /** 半句不受句数约束，但也不能无限增长（长时间无句读符的语音流） */
    private void trimPending() {
        int overflow = pending.length() - maxChars;
        if (overflow > 0) {
            pending.delete(0, overflow);
        }
    }

    private List<String> windowParts() {
        List<String> parts = new ArrayList<>(sentences);
        if (!pending.isEmpty()) {
            parts.add(pending.toString());
        }
        // 未完结半句也占一句预算：窗口是"最近 N 句"，不是"最近 N 个已完结句 + 半句"
        int skip = parts.size() - maxSentences;
        return skip > 0 ? List.copyOf(parts.subList(skip, parts.size())) : List.copyOf(parts);
    }

    private static boolean isTerminator(char c) {
        for (char terminator : TERMINATORS) {
            if (c == terminator) {
                return true;
            }
        }
        return false;
    }
}
