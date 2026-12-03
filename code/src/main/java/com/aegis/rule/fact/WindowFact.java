package com.aegis.rule.fact;

import java.util.List;
import java.util.Objects;

/**
 * 事中稽查事实（滑动窗口）
 *
 * 为 P2（Guard Agent）预留：窗口文本、句子列表、序号。
 *
 * @param sessionId    会话
 * @param text         窗口内的拼接文本
 * @param sentences    窗口内的句子（供语境排除使用）
 * @param windowSeq    窗口序号
 */
public record WindowFact(String sessionId, String text, List<String> sentences, long windowSeq) {

    public WindowFact {
        Objects.requireNonNull(sessionId, "sessionId cannot be null");
        sentences = sentences == null ? List.of() : List.copyOf(sentences);
    }
}
