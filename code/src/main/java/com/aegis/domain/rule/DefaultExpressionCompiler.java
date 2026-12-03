package com.aegis.domain.rule;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * 默认谓词编译器（组合模式）
 *
 * 关键约定：
 * 1. 三值逻辑：字段缺失时子表达式为"未知"（null），最终对外的 Predicate 只把
 *    TRUE 视为命中。因此 NOT 不会把"缺数据"反转成命中——缺数据时既不放行也不误报。
 * 2. 数值比较统一走 BigDecimal，避免 Integer/Long/Double 混用导致漏判。
 * 3. 类型不匹配（如对数字做 containsAny）抛 IllegalArgumentException，视为规则配置
 *    错误。字段类型无法在加载期静态推断，因此该错误在首次求值时暴露，并由
 *    CompiledRuleSet 附加规则 ID；应在启动自检（Day 3 装配）与单元测试中覆盖。
 */
public final class DefaultExpressionCompiler implements ExpressionCompiler {

    @Override
    public Predicate<EvalContext> compile(Expression expression) {
        Objects.requireNonNull(expression, "expression cannot be null");
        Internal compiled = compileInternal(expression);
        return ctx -> Boolean.TRUE.equals(compiled.test(ctx));
    }

    /**
     * 内部三值谓词：TRUE / FALSE / null(未知)
     */
    @FunctionalInterface
    private interface Internal {
        Boolean test(EvalContext ctx);
    }

    private Internal compileInternal(Expression expression) {
        return switch (expression) {
            case FieldExpr field -> compileField(field);
            case AllExpr all -> compileAll(all);
            case AnyExpr any -> compileAny(any);
            case NotExpr not -> compileNot(not);
        };
    }

    private Internal compileField(FieldExpr expression) {
        String field = expression.field();
        Operator op = expression.op();
        Object expected = expression.value();
        // 正则在规则包加载时编译一次，不在每次求值时重复编译
        Pattern pattern = op.requiresPatternValue() ? Pattern.compile(expected.toString()) : null;

        return ctx -> {
            Object actual = ctx.get(field);
            if (actual == null) {
                return null; // 未知：数据缺失，规则既不算命中也不算未命中
            }
            return switch (op) {
                case EQ -> equalsValue(actual, expected);
                case NE -> !equalsValue(actual, expected);
                case GT -> compare(actual, expected) > 0;
                case GTE -> compare(actual, expected) >= 0;
                case LT -> compare(actual, expected) < 0;
                case LTE -> compare(actual, expected) <= 0;
                case BETWEEN -> between(actual, asCollection(op, expected));
                case NOT_BETWEEN -> !between(actual, asCollection(op, expected));
                case CONTAINS_ANY -> containsAny(actual, asCollection(op, expected));
                case NOT_CONTAINS -> !containsAny(actual, asCollection(op, expected));
                case MATCHES -> patternMatches(actual, pattern);
                case NOT_MATCHES -> !patternMatches(actual, pattern);
            };
        };
    }

    private Internal compileAll(AllExpr expression) {
        List<Internal> children = expression.children().stream().map(this::compileInternal).toList();
        return ctx -> {
            boolean unknown = false;
            for (Internal child : children) {
                Boolean result = child.test(ctx);
                if (Boolean.FALSE.equals(result)) {
                    return false; // 与逻辑：一个不成立即可短路
                }
                if (result == null) {
                    unknown = true;
                }
            }
            return unknown ? null : true;
        };
    }

    private Internal compileAny(AnyExpr expression) {
        List<Internal> children = expression.children().stream().map(this::compileInternal).toList();
        return ctx -> {
            boolean unknown = false;
            for (Internal child : children) {
                Boolean result = child.test(ctx);
                if (Boolean.TRUE.equals(result)) {
                    return true; // 或逻辑：一个成立即可短路
                }
                if (result == null) {
                    unknown = true;
                }
            }
            return unknown ? null : false;
        };
    }

    private Internal compileNot(NotExpr expression) {
        Internal child = compileInternal(expression.child());
        return ctx -> {
            Boolean result = child.test(ctx);
            return result == null ? null : !result;
        };
    }

    // ==================== 求值辅助 ====================

    private static Collection<?> asCollection(Operator op, Object value) {
        if (value instanceof Collection<?> collection) {
            return collection;
        }
        throw new IllegalArgumentException(op + " requires a collection value");
    }

    private static boolean equalsValue(Object actual, Object expected) {
        BigDecimal left = toBigDecimal(actual);
        BigDecimal right = toBigDecimal(expected);
        if (left != null && right != null) {
            return left.compareTo(right) == 0;
        }
        if (actual instanceof Instant instant) {
            Instant other = toInstant(expected);
            if (other != null) {
                return instant.equals(other);
            }
        }
        if (actual instanceof CharSequence || expected instanceof CharSequence) {
            return String.valueOf(actual).equals(String.valueOf(expected));
        }
        return actual.equals(expected);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static int compare(Object actual, Object expected) {
        BigDecimal left = toBigDecimal(actual);
        BigDecimal right = toBigDecimal(expected);
        if (left != null && right != null) {
            return left.compareTo(right);
        }
        if (actual instanceof Instant instant) {
            Instant other = toInstant(expected);
            if (other != null) {
                return instant.compareTo(other);
            }
        }
        if (actual instanceof Comparable comparable && expected != null && actual.getClass().isInstance(expected)) {
            return comparable.compareTo(expected);
        }
        throw new IllegalArgumentException(
                "Cannot compare " + typeName(actual) + " with " + typeName(expected));
    }

    private static boolean between(Object actual, Collection<?> range) {
        Iterator<?> iterator = range.iterator();
        Object lower = iterator.next();
        Object upper = iterator.next();
        return compare(actual, lower) >= 0 && compare(actual, upper) <= 0;
    }

    private static boolean containsAny(Object actual, Collection<?> expected) {
        String text = toSearchableText(actual);
        return expected.stream()
                .map(String::valueOf)
                .anyMatch(text::contains);
    }

    /** 字符串直接匹配；集合（如滑动窗口的句子列表）按元素逐个匹配 */
    private static String toSearchableText(Object actual) {
        if (actual instanceof CharSequence text) {
            return text.toString();
        }
        if (actual instanceof Collection<?> collection) {
            return collection.stream().map(String::valueOf).reduce("", (a, b) -> a + "\n" + b);
        }
        throw new IllegalArgumentException(
                "CONTAINS_ANY requires text or collection input but got " + typeName(actual));
    }

    private static boolean patternMatches(Object actual, Pattern pattern) {
        if (!(actual instanceof CharSequence text)) {
            throw new IllegalArgumentException(
                    "MATCHES requires text input but got " + typeName(actual));
        }
        // find()：正则按子串命中，符合合规规则"话术中出现即命中"的语义
        return pattern.matcher(text).find();
    }

    private static BigDecimal toBigDecimal(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof BigInteger integer) {
            return new BigDecimal(integer);
        }
        if (value instanceof Number number) {
            if (number instanceof Double || number instanceof Float) {
                double d = number.doubleValue();
                if (Double.isNaN(d) || Double.isInfinite(d)) {
                    return null;
                }
                return BigDecimal.valueOf(d);
            }
            return BigDecimal.valueOf(number.longValue());
        }
        if (value instanceof CharSequence text) {
            try {
                return new BigDecimal(text.toString().trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static Instant toInstant(Object value) {
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof CharSequence text) {
            try {
                return Instant.parse(text.toString().trim());
            } catch (DateTimeParseException e) {
                return null;
            }
        }
        return null;
    }

    private static String typeName(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName();
    }
}
