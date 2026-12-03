package com.aegis.domain.rule;

import java.util.List;

/**
 * 逻辑与：所有子表达式均成立才命中
 */
public record AllExpr(List<Expression> children) implements Expression {

    public AllExpr {
        if (children == null || children.isEmpty()) {
            throw new IllegalArgumentException("all requires at least one child expression");
        }
        children = List.copyOf(children);
    }
}
