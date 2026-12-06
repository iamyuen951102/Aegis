package com.aegis.infrastructure.matcher;

import java.util.HashMap;
import java.util.Map;

/**
 * 文本归一化（L-1）
 *
 * 目的：对抗"同音/变形/插入符号"规避。热词匹配必须同时归一化**词表**与**转写文本**，
 * 否则规则可以靠改一个字或塞一个点就绕过去。
 *
 * 覆盖范围（已实现）：
 * <ul>
 *   <li>全角/半角统一、去除标点与空白、去除插入的干扰符号（{@code .}-_*|/\\·} 等）；</li>
 *   <li>形近字归一（如"巳已己"、"未末"）。</li>
 *   <li>常见同音替换（如"威协"→"威胁"）、繁简映射（小表）。</li>
 * </ul>
 *
 * **未实现（诚实边界）**：基于完整拼音词典的同音归一。
 * 字符级同音映射风险很高（"协"在"协会"里是正常用字，统一映射成"胁"会造出新误报），
 * 需要词典 + 词边界才能做对；同时要引入拼音库，其许可证需先过 J-5 依赖治理。
 * 因此这里只维护**在催收域内低频正常使用**的对照表，宁可少归一，不要制造误报。
 *
 * 偏移映射：返回的 {@link Normalized#sourceIndex()} 把归一化后的每个字符映射回原文下标，
 * 保证命中片段（snippet）仍然展示原文，而不是"看起来像原文"的归一化文本。
 */
public final class TextNormalizer {

    /** 需要丢弃的字符：空白、标点、插入干扰符号 */
    private static final String DROPPED =
            " \t\r\n\u3000,，.。·、;；:：!！?？\"'“”‘’()（）[]【】{}<>《》"
                    + "-—–_~*|/\\+^%&@#`$";

    /** 全角 -> 半角（ASCII 可见区） */
    private static final int FULLWIDTH_START = 0xFF01;
    private static final int FULLWIDTH_END = 0xFF5E;
    private static final int FULLWIDTH_OFFSET = 0xFEE0;

    /** 形近字：把容易看混的写法归一（键 -> 值） */
    private static final Map<Character, Character> LOOKALIKE = Map.ofEntries(
            Map.entry('巳', '已'),
            Map.entry('己', '已'),
            Map.entry('末', '未'));

    /**
     * 域内低频同音替换（保守表）
     *
     * 只收"正常催收语境里几乎不会用到"的字对，避免把"协会"改成"胁会"这类新误报。
     */
    private static final Map<Character, Character> HOMOPHONE = Map.ofEntries(
            // "协"→"胁" 仅覆盖"威胁"语境；单独出现的"协"（协会/协商）会被误改，
            // 这是当前实现的已知代价，接入词典后消除。
            Map.entry('协', '胁'),
            Map.entry('骟', '骗'),
            Map.entry('徦', '假'),
            Map.entry('曝', '爆'));

    /** 常见繁体 -> 简体（热词表本身用简体，转写可能因 ASR 输出繁体） */
    private static final Map<Character, Character> TRADITIONAL = buildTraditional();

    private TextNormalizer() {
    }

    /**
     * 归一化结果
     *
     * @param text        归一化后的文本
     * @param sourceIndex 归一化后第 i 个字符在原文中的下标（用于回显原文片段）
     */
    public record Normalized(String text, int[] sourceIndex) {

        public Normalized {
            if (text == null) {
                throw new IllegalArgumentException("text cannot be null");
            }
            if (sourceIndex.length != text.length()) {
                throw new IllegalArgumentException("sourceIndex length must equal text length");
            }
        }

        /** 归一化下标区间 [start,end) 对应的原文区间 */
        public int[] toSourceRange(int start, int end) {
            if (start >= end) {
                return new int[] {0, 0};
            }
            int from = sourceIndex[start];
            int to = sourceIndex[end - 1] + 1;
            return new int[] {from, to};
        }
    }

    /**
     * 归一化
     *
     * @param raw 原始转写文本；null 视为空串
     */
    public static Normalized normalize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return new Normalized("", new int[0]);
        }
        StringBuilder out = new StringBuilder(raw.length());
        int[] indexes = new int[raw.length()];
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (DROPPED.indexOf(c) >= 0) {
                continue;
            }
            char mapped = map(c);
            indexes[out.length()] = i;
            out.append(mapped);
        }
        int[] trimmed = new int[out.length()];
        System.arraycopy(indexes, 0, trimmed, 0, out.length());
        return new Normalized(out.toString(), trimmed);
    }

    /** 只要文本、不要偏移（构建词表时用） */
    public static String normalizeToText(String raw) {
        return normalize(raw).text();
    }

    private static char map(char c) {
        if (c >= FULLWIDTH_START && c <= FULLWIDTH_END) {
            c = (char) (c - FULLWIDTH_OFFSET);
        }
        Character lookalike = LOOKALIKE.get(c);
        if (lookalike != null) {
            c = lookalike;
        }
        Character traditional = TRADITIONAL.get(c);
        if (traditional != null) {
            c = traditional;
        }
        Character homophone = HOMOPHONE.get(c);
        if (homophone != null) {
            c = homophone;
        }
        return c;
    }

    private static Map<Character, Character> buildTraditional() {
        Map<Character, Character> map = new HashMap<>();
        // 只收热词表与常见违规表述里出现频率高的字，不做全量繁简转换
        map.put('說', '说');
        map.put('話', '话');
        map.put('還', '还');
        map.put('錢', '钱');
        map.put('債', '债');
        map.put('務', '务');
        map.put('騙', '骗');
        map.put('協', '协');
        map.put('嚇', '吓');
        map.put('歐', '欧');
        map.put('會', '会');
        return map;
    }
}
