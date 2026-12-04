package com.aegis.infrastructure.ledger;

/**
 * 命中片段脱敏
 *
 * 片段来自通话原文，长期留存违反最小化原则：超过 12 个字符即截断为"前 8 + … + 后 8"，
 * 既保留可核对的首尾，又不落整句。
 */
public final class SnippetMasker {

    /** 超过该长度才截断（短片段本身信息量有限，保留原样更利于核对） */
    private static final int MAX_KEEP_LENGTH = 12;
    private static final int EDGE_LENGTH = 8;
    private static final String ELLIPSIS = "…";

    private SnippetMasker() {
    }

    public static String mask(String snippet) {
        if (snippet == null || snippet.length() <= MAX_KEEP_LENGTH) {
            return snippet;
        }
        return snippet.substring(0, EDGE_LENGTH) + ELLIPSIS
                + snippet.substring(snippet.length() - EDGE_LENGTH);
    }
}
