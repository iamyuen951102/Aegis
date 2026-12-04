package com.aegis.infrastructure.matcher;

import java.util.Objects;

/**
 * 一次禁语命中
 *
 * 位置语义：{@code startPos} 为在原文本中的 0 基字符下标（含），
 * {@code endPos} 为结束下标（不含），因此 {@code text.substring(startPos, endPos)}
 * 恒等于 {@code pattern} 的原文片段。大小写不敏感匹配时下标仍对应原文本，
 * 因为归一化是逐字符一对一映射（不做多字符 case folding）。
 *
 * @param pattern  命中的模式（构建时的原始写法，非小写化后的副本）
 * @param startPos 起始下标（含）
 * @param endPos   结束下标（不含）
 */
public record MatchResult(String pattern, int startPos, int endPos) {

    public MatchResult {
        Objects.requireNonNull(pattern, "pattern cannot be null");
        if (startPos < 0) {
            throw new IllegalArgumentException("startPos cannot be negative");
        }
        if (endPos <= startPos) {
            throw new IllegalArgumentException("endPos must be greater than startPos");
        }
    }

    /** 命中长度（字符数） */
    public int length() {
        return endPos - startPos;
    }

    /**
     * 取出原文本中的命中片段（告警/留痕用）
     *
     * @throws IndexOutOfBoundsException 原文本与位置不匹配（调用方传错文本）
     */
    public String snippet(String text) {
        Objects.requireNonNull(text, "text cannot be null");
        return text.substring(startPos, endPos);
    }
}
