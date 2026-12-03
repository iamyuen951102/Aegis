package com.aegis.domain.rule;

import java.util.Locale;
import java.util.Map;

/**
 * 谓词操作符
 *
 * 命名策略：枚举使用 SCREAMING_SNAKE_CASE，YAML 中允许 camelCase / snake_case /
 * kebab-case（notBetween / not_between / NOT_BETWEEN 等价），另接受少量别名（regex）。
 */
public enum Operator {
    EQ,
    NE,
    GT,
    GTE,
    LT,
    LTE,
    BETWEEN,
    NOT_BETWEEN,
    CONTAINS_ANY,
    NOT_CONTAINS,
    MATCHES,
    NOT_MATCHES;

    /** YAML 中常见但不在枚举名内的写法 */
    private static final Map<String, Operator> ALIASES = Map.of(
            "regex", MATCHES,
            "notregex", NOT_MATCHES,
            "contains", CONTAINS_ANY
    );

    /**
     * 从 YAML 文本解析操作符
     *
     * @throws IllegalArgumentException 文本为空或无法识别
     */
    public static Operator fromToken(String token) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("operator cannot be blank");
        }
        String normalized = normalize(token);
        for (Operator op : values()) {
            if (normalize(op.name()).equals(normalized)) {
                return op;
            }
        }
        Operator alias = ALIASES.get(normalized);
        if (alias != null) {
            return alias;
        }
        throw new IllegalArgumentException("Unknown operator: '" + token + "'");
    }

    /** BETWEEN / CONTAINS_ANY 等需要集合类型取值 */
    public boolean requiresCollectionValue() {
        return this == BETWEEN || this == NOT_BETWEEN
                || this == CONTAINS_ANY || this == NOT_CONTAINS;
    }

    /** MATCHES / NOT_MATCHES 需要正则字符串 */
    public boolean requiresPatternValue() {
        return this == MATCHES || this == NOT_MATCHES;
    }

    private static String normalize(String raw) {
        return raw.trim().toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
    }
}
