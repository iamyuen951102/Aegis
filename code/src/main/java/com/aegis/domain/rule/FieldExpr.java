package com.aegis.domain.rule;

import java.util.Collection;
import java.util.Objects;

/**
 * 单字段谓词：ctx.get(field) OP value
 *
 * @param field 字段路径，支持嵌套（如 callTime.localHour）
 * @param op    操作符
 * @param value 期望值（集合型操作符为 Collection，正则型为 CharSequence）
 */
public record FieldExpr(String field, Operator op, Object value) implements Expression {

    public FieldExpr {
        if (field == null || field.isBlank()) {
            throw new IllegalArgumentException("field cannot be blank");
        }
        Objects.requireNonNull(op, "operator cannot be null");
        if (value == null) {
            // 用 IAE 而非 NPE：value 来自 YAML 配置，属配置错误，调用方需要可读的提示
            throw new IllegalArgumentException("value cannot be null");
        }

        if (op.requiresCollectionValue()) {
            if (!(value instanceof Collection<?> values)) {
                throw new IllegalArgumentException(
                        op + " requires a collection value but got " + value.getClass().getName());
            }
            if (values.isEmpty()) {
                throw new IllegalArgumentException(op + " requires a non-empty value list");
            }
            if ((op == Operator.BETWEEN || op == Operator.NOT_BETWEEN) && values.size() != 2) {
                throw new IllegalArgumentException(op + " requires exactly 2 boundary values, got " + values.size());
            }
        }
        if (op.requiresPatternValue()) {
            if (!(value instanceof CharSequence pattern)) {
                throw new IllegalArgumentException(
                        op + " requires a string pattern but got " + value.getClass().getName());
            }
            if (pattern.isEmpty()) {
                throw new IllegalArgumentException(op + " requires a non-empty pattern");
            }
        }
    }
}
