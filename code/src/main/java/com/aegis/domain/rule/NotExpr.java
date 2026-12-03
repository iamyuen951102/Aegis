package com.aegis.domain.rule;

import java.util.Objects;

/**
 * 逻辑非
 */
public record NotExpr(Expression child) implements Expression {

    public NotExpr {
        Objects.requireNonNull(child, "child cannot be null");
    }
}
