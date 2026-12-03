package com.aegis.domain.rule;

import java.util.Locale;

/**
 * 规则分类
 */
public enum Category {
    /** 时间窗口（禁呼时段） */
    TIME_WINDOW,
    /** 频次限制 */
    FREQUENCY,
    /** 黑名单 */
    BLACKLIST,
    /** 禁语 */
    PROHIBITED_PHRASE,
    /** 流程规范 */
    PROCESS;

    /**
     * 从 YAML 文本解析分类（大小写不敏感）
     */
    public static Category fromToken(String token) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("category cannot be blank");
        }
        try {
            return Category.valueOf(token.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown category: '" + token + "'", e);
        }
    }
}
