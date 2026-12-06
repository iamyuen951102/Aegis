package com.aegis.infrastructure.matcher;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Aho-Corasick 多模式匹配（事中稽查禁语初筛）
 *
 * 为什么不用正则逐条 {@code matches}：
 * 1. **扫描复杂度**：AC 为 O(n + 命中数)，与模式数量无关；N 条禁语逐个跑正则最坏是 O(N·n)，
 *    且 200+ 条禁语在 500ms 稽查预算内不可控。
 * 2. **定位能力**：正则只能回答"是否出现"，AC 能给出每条命中的起止下标，
 *    告警需要告诉业务"第几个字到第几个字"。
 * 3. **职责边界**：模式库（禁语词表）由规则/配置侧提供，本类只做**字面量**多模式匹配，
 *    不做语义判定；语义判定仍由 DRL 规则负责（DRL 是规则唯一作者格式）。
 *
 * 语境排除（contextDeny）：
 * 命中本身不等于违规。"上门" 在"预约上门服务"里是合法业务用语；"你再不还我就上门"
 * 出现在"客户说"之后是坐席复述客户原话而非坐席威胁。因此每个命中都要经过一次
 * 语境检查：**仅在同句范围内**（句读符 {@code 。！？；!?;\n\r}）查找排除短语，
 * 命中即抑制该条。取舍与 {@code rules/guard.drl} 的注释一致 —— 宁可漏报不误报。
 *
 * 大小写：构建与匹配时都做逐字符 {@link Character#toLowerCase(char)} 归一化，
 * 下标保持一对一，因此 {@link MatchResult#snippet(String)} 取到的始终是原文本片段。
 * 已知局限：不做 Unicode 多字符 case folding（如 ß/İ），中文场景无影响。
 *
 * 线程安全：构建完成后本类不再写入任何节点字段（Trie 已编译为只读状态机），
 * 可被多线程共享（Guard 阶段按会话并发调用）。
 *
 * 接线：本类在 Task-5.1 中由 GuardAgent 注入使用（当前为独立基础设施交付，尚无调用方）。
 */
public final class AhoCorasickMatcher {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(AhoCorasickMatcher.class);

    /** 起始下标升序，同起点最长优先（{@code endPos} 降序） */
    private static final Comparator<MatchResult> MATCH_ORDER =
            Comparator.comparingInt(MatchResult::startPos)
                    .thenComparing(Comparator.comparingInt(MatchResult::endPos).reversed());

    /**
     * 默认语境排除短语
     *
     * 取自 {@code rules/guard.drl} 的 contextDeny 口径，但只取**字面量子集**：
     * DRL 的 {@code 复述.{0,6}原话} 带中间通配，本类只支持字面短语，不做正则。
     * 这种"少排除"的方向是安全的：AC 只是初筛，多报会交给 DRL 再判；反之漏排除才会造成误报。
     *
     * 两组来源，**口径并不相同**，勿混用：
     * 1. 说话人归属 —— 坐席复述/转述客户原话，不构成坐席违规（对应 guard.drl 的 contextDeny 字面量子集）；
     * 2. "上门" 的合法业务搭配 —— 预约上门、上门服务等，**DRL 中并无对应排除**，是本类额外的降噪。
     *    因此 AC 的语境排除只影响定位/高亮，不影响判定：判定口径永远是 DRL
     *    （`GuardAgentTest#acContextDenyDoesNotSuppressRuleAlert` 钉死这条边界）。
     */
    public static final List<String> DEFAULT_CONTEXT_DENY = List.of(
            "客户方陈述",
            "客户说",
            "复述原话",
            "客户辱骂",
            "预约上门",
            "上门服务",
            "上门取件",
            "上门维修",
            "上门拜访");

    /** 句子边界字符：语境检查只在本句内进行 */
    private static final char[] SENTENCE_BOUNDARIES = {'。', '！', '？', '；', '!', '?', ';', '\n', '\r'};

    /** 超长句（无句读符）时的语境检查兜底半径：只看命中前后各 40 字 */
    private static final int CONTEXT_RADIUS = 40;

    private final List<Node> nodes;
    private final List<String> patterns;
    private final List<String> denyContexts;

    /** 用默认语境排除短语构建 */
    public AhoCorasickMatcher(List<String> patterns) {
        this(patterns, DEFAULT_CONTEXT_DENY);
    }

    /**
     * @param patterns     禁语模式（字面量，不可为空白；重复项自动去重）
     * @param contextDeny  语境排除短语；传空列表表示关闭语境排除（仅测试/自检场景）
     */
    public AhoCorasickMatcher(List<String> patterns, List<String> contextDeny) {
        Objects.requireNonNull(patterns, "patterns cannot be null");
        this.patterns = normalizedPatterns(patterns);
        if (this.patterns.isEmpty()) {
            throw new IllegalArgumentException("patterns cannot be empty");
        }
        this.denyContexts = List.copyOf(Objects.requireNonNull(contextDeny, "contextDeny cannot be null"));
        this.nodes = buildTrie(this.patterns);
    }

    /**
     * 扫描文本，返回未被语境排除的全部命中
     *
     * 结果顺序：起始下标升序；同一下标时最长模式在前（"上门讨债" 先于 "上门"）。
     *
     * @param text 待扫描文本（可为空串）
     */
    public List<MatchResult> match(String text) {
        Objects.requireNonNull(text, "text cannot be null");
        if (text.isEmpty()) {
            return List.of();
        }
        // 归一化后再扫描（L-1）：同音/形近/插入符号/繁简/全半角的差异不应让规则失效。
        // sourceIndex 把命中位置映回原文，保证 snippet 仍是原文而不是归一化文本。
        TextNormalizer.Normalized normalized = TextNormalizer.normalize(text);
        if (normalized.text().isEmpty()) {
            // 文本全是标点/符号：退回原文匹配，保证"字面量符号模式"的既有语义不丢
            normalized = identityNormalization(text);
        }
        char[] probe = lowerCaseChars(normalized.text());
        List<MatchResult> hits = new ArrayList<>();
        int state = 0;
        for (int i = 0; i < probe.length; i++) {
            state = transition(state, probe[i]);
            List<Integer> out = nodes.get(state).outputs;
            for (int k = 0; k < out.size(); k++) {
                int patternIndex = out.get(k);
                int start = i + 1 - this.patterns.get(patternIndex).length();
                int[] sourceRange = normalized.toSourceRange(start, i + 1);
                if (!isSuppressedByContext(text, sourceRange[0], sourceRange[1])) {
                    hits.add(new MatchResult(this.patterns.get(patternIndex), sourceRange[0], sourceRange[1]));
                }
            }
        }
        hits.sort(MATCH_ORDER);
        return List.copyOf(hits);
    }

    /** 恒等映射：不做归一化，用于"归一化后为空"的纯符号文本 */
    private static TextNormalizer.Normalized identityNormalization(String text) {
        int[] indexes = new int[text.length()];
        for (int i = 0; i < indexes.length; i++) {
            indexes[i] = i;
        }
        return new TextNormalizer.Normalized(text, indexes);
    }

    /** 模式数量（启动日志/指标用） */
    public int patternCount() {
        return patterns.size();
    }

    /** 语境排除短语（只读，便于日志与自检） */
    public List<String> denyContexts() {
        return denyContexts;
    }

    // ---------------------------------------------------------------- 构建

    private static List<String> normalizedPatterns(List<String> patterns) {
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String pattern : patterns) {
            if (pattern == null) {
                throw new IllegalArgumentException("pattern cannot be null");
            }
            if (pattern.isBlank()) {
                throw new IllegalArgumentException("pattern cannot be blank");
            }
            // 词表与文本走同一套归一化，否则"威.胁"能匹配但"威胁"不能（或反之）
            String normalizedPattern = TextNormalizer.normalizeToText(pattern);
            if (normalizedPattern.isEmpty()) {
                // 纯符号模式（如 ".*"）：归一化会丢弃标点，因此它只能命中"全是符号"的文本。
                // 保留原样并告警，避免词表里混入这类条目却以为它在生效。
                log.warn("热词全为标点/符号，归一化后无有效字符，只能命中纯符号文本：pattern={}", pattern);
                unique.add(pattern);
                continue;
            }
            unique.add(normalizedPattern);
        }
        return List.copyOf(unique);
    }

    /**
     * 建 Trie + BFS 建失败指针
     *
     * 失败指针的语义：当前串的最长真后缀对应节点。建指针时把失败节点的 outputs
     * 合并进当前节点，匹配阶段就无需沿失败链回溯取输出，保证 O(n + 命中数)。
     */
    private static List<Node> buildTrie(List<String> patterns) {
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node());  // 0 号节点为根
        for (int patternIndex = 0; patternIndex < patterns.size(); patternIndex++) {
            char[] chars = lowerCaseChars(patterns.get(patternIndex));
            int state = 0;
            for (char c : chars) {
                Integer next = nodes.get(state).children.get(c);
                if (next == null) {
                    nodes.add(new Node());
                    next = nodes.size() - 1;
                    nodes.get(state).children.put(c, next);
                }
                state = next;
            }
            nodes.get(state).outputs.add(patternIndex);
        }

        Deque<Integer> queue = new ArrayDeque<>();
        for (Integer child : nodes.get(0).children.values()) {
            nodes.get(child).fail = 0;
            queue.add(child);
        }
        while (!queue.isEmpty()) {
            int current = queue.poll();
            Node node = nodes.get(current);
            for (Map.Entry<Character, Integer> entry : node.children.entrySet()) {
                char c = entry.getKey();
                int child = entry.getValue();
                int fail = node.fail;
                while (fail != 0 && !nodes.get(fail).children.containsKey(c)) {
                    fail = nodes.get(fail).fail;
                }
                Integer failChild = nodes.get(fail).children.get(c);
                // child 是 int，这里显式取值比较，避免看起来像 Integer 引用相等
                nodes.get(child).fail = (failChild == null || failChild.intValue() == child) ? 0 : failChild;
                nodes.get(child).outputs.addAll(nodes.get(nodes.get(child).fail).outputs);
                queue.add(child);
            }
        }
        return List.copyOf(nodes);
    }

    /** 状态转移：沿失败链回退直到能消化当前字符（根节点兜底） */
    private int transition(int state, char c) {
        int current = state;
        while (true) {
            Integer next = nodes.get(current).children.get(c);
            if (next != null) {
                return next;
            }
            if (current == 0) {
                return 0;
            }
            current = nodes.get(current).fail;
        }
    }

    private static char[] lowerCaseChars(String text) {
        char[] chars = new char[text.length()];
        for (int i = 0; i < chars.length; i++) {
            chars[i] = Character.toLowerCase(text.charAt(i));
        }
        return chars;
    }

    // ---------------------------------------------------------------- 语境排除

    private boolean isSuppressedByContext(String text, int start, int end) {
        if (denyContexts.isEmpty()) {
            return false;
        }
        int from = sentenceStart(text, start);
        int to = sentenceEnd(text, end);
        if (to - from > CONTEXT_RADIUS * 2) {
            // 无句读符的超长句：只检查命中邻近区域，避免一次命中扫全篇
            from = Math.max(from, start - CONTEXT_RADIUS);
            to = Math.min(to, end + CONTEXT_RADIUS);
        }
        for (String deny : denyContexts) {
            if (containsIgnoreCase(text, from, to, deny)) {
                return true;
            }
        }
        return false;
    }

    /** 向前找本句起点（越过句读符） */
    private static int sentenceStart(String text, int start) {
        int index = start - 1;
        while (index >= 0 && !isBoundary(text.charAt(index))) {
            index--;
        }
        return index + 1;
    }

    /** 向后找本句终点（含句读符） */
    private static int sentenceEnd(String text, int end) {
        int index = end;
        while (index < text.length() && !isBoundary(text.charAt(index))) {
            index++;
        }
        return Math.min(text.length(), index + 1);
    }

    private static boolean isBoundary(char c) {
        for (char boundary : SENTENCE_BOUNDARIES) {
            if (c == boundary) {
                return true;
            }
        }
        return false;
    }

    /** 在 [from, to) 区间内做大小写不敏感的包含判断（不产生子串对象） */
    private static boolean containsIgnoreCase(String text, int from, int to, String needle) {
        int span = needle.length();
        int last = to - span;
        for (int i = from; i <= last; i++) {
            if (text.regionMatches(true, i, needle, 0, span)) {
                return true;
            }
        }
        return false;
    }

    /** Trie 节点：子节点、失败指针、落在本节点的模式下标 */
    private static final class Node {

        private final Map<Character, Integer> children = new HashMap<>(2);
        private final List<Integer> outputs = new ArrayList<>(2);
        private int fail;
    }
}
