package com.aegis.infrastructure.window;

import java.util.List;
import java.util.Objects;

/**
 * 一次"追加 + 取窗口"的原子视图
 *
 * 为什么需要它：{@code append / getSnapshot / sentences / appendSeq} 各自同步，
 * 若调用方分三次读取，同一会话并发注入两帧时会拿到"杂交"窗口
 * （快照已含 B 帧文本、序号还是 A 帧的序号），规则将对着不一致的输入判定。
 *
 * @param snapshot  窗口快照（最近 maxChars 字 + maxSentences 句）
 * @param sentences 窗口句子列表（最后一项可能是未完结半句，对应 WindowFact.sentences）
 * @param appendSeq 已追加次数（对应 WindowFact.windowSeq）
 */
public record WindowFrame(String snapshot, List<String> sentences, long appendSeq) {

    public WindowFrame {
        Objects.requireNonNull(snapshot, "snapshot cannot be null");
        sentences = sentences == null ? List.of() : List.copyOf(sentences);
        if (appendSeq < 0) {
            throw new IllegalArgumentException("appendSeq cannot be negative");
        }
    }
}
