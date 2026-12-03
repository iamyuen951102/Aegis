package com.aegis.domain.rule;

import java.util.List;

/**
 * 逻辑或：任一子表达式成立即命中
 */
public record AnyExpr(List<Expression> children) implements Expression {

    public AnyExpr {
        if (children == null || children.isEmpty()) {
            throw new IllegalArgumentException("any requires at least one child expression");
        }
        children = List.copyOf(children);
    }
}
