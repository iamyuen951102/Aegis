package com.aegis.domain.rule;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

class DefaultExpressionCompilerTest {

    private final ExpressionCompiler compiler = new DefaultExpressionCompiler();

    private boolean evaluate(Expression expression, MapEvalContext ctx) {
        return compiler.compile(expression).test(ctx);
    }

    @Test
    void eqComparesNumbersAcrossBoxedTypes() {
        MapEvalContext ctx = MapEvalContext.builder().set("todayCallCount", 3.0).build();

        assertTrue(evaluate(new FieldExpr("todayCallCount", Operator.EQ, 3), ctx));
        assertTrue(evaluate(new FieldExpr("todayCallCount", Operator.EQ, 3L), ctx));
        assertFalse(evaluate(new FieldExpr("todayCallCount", Operator.EQ, 4), ctx));
    }

    @Test
    void eqComparesBooleansAndStrings() {
        MapEvalContext ctx = MapEvalContext.builder()
                .set("inBlacklist", true)
                .set("status", "COMPLETED")
                .build();

        assertTrue(evaluate(new FieldExpr("inBlacklist", Operator.EQ, true), ctx));
        assertTrue(evaluate(new FieldExpr("status", Operator.EQ, "COMPLETED"), ctx));
        assertFalse(evaluate(new FieldExpr("status", Operator.EQ, "completed"), ctx));
    }

    @Test
    void neInvertsEq() {
        MapEvalContext ctx = MapEvalContext.builder().set("status", "ACTIVE").build();

        assertTrue(evaluate(new FieldExpr("status", Operator.NE, "COMPLETED"), ctx));
        assertFalse(evaluate(new FieldExpr("status", Operator.NE, "ACTIVE"), ctx));
    }

    @Test
    void gteAndLtCompareNumerically() {
        MapEvalContext ctx = MapEvalContext.builder().set("todayCallCount", 3).build();

        assertTrue(evaluate(new FieldExpr("todayCallCount", Operator.GTE, 3), ctx));
        assertTrue(evaluate(new FieldExpr("todayCallCount", Operator.GT, 2), ctx));
        assertFalse(evaluate(new FieldExpr("todayCallCount", Operator.GT, 3), ctx));
        assertTrue(evaluate(new FieldExpr("todayCallCount", Operator.LTE, 3), ctx));
        assertTrue(evaluate(new FieldExpr("todayCallCount", Operator.LT, 4), ctx));
    }

    @Test
    void betweenIsInclusiveOnBothBounds() {
        MapEvalContext ctx = MapEvalContext.builder()
                .set("callTime.localHour", 8)
                .build();
        Expression within = new FieldExpr("callTime.localHour", Operator.BETWEEN, List.of(8, 21));

        assertTrue(evaluate(within, ctx));
        assertFalse(evaluate(within,
                MapEvalContext.builder().set("callTime.localHour", 22).build()));
    }

    @Test
    void notBetweenHitOutsideAllowedWindow() {
        // PC-001：不在 8:00-21:00 时段即命中
        Expression rule = new FieldExpr("callTime.localHour", Operator.NOT_BETWEEN, List.of(8, 21));

        assertTrue(evaluate(rule, MapEvalContext.builder().set("callTime.localHour", 22).build()));
        assertTrue(evaluate(rule, MapEvalContext.builder().set("callTime.localHour", 7).build()));
        assertFalse(evaluate(rule, MapEvalContext.builder().set("callTime.localHour", 12).build()));
    }

    @Test
    void containsAnyMatchesAnyToken() {
        Expression rule = new FieldExpr("window.text", Operator.CONTAINS_ANY,
                List.of("上门", "爆通讯录", "起诉你"));

        assertTrue(evaluate(rule, MapEvalContext.builder()
                .set("window.text", "我明天上门找你").build()));
        assertFalse(evaluate(rule, MapEvalContext.builder()
                .set("window.text", "请您按时还款").build()));
    }

    @Test
    void containsAnySearchesCollectionSentences() {
        // 滑动窗口以句子列表形式提供输入
        Expression rule = new FieldExpr("window.sentences", Operator.CONTAINS_ANY, List.of("让你坐牢"));

        assertTrue(evaluate(rule, MapEvalContext.builder()
                .set("window.sentences", List.of("今天必须还", "不还让你坐牢"))
                .build()));
    }

    @Test
    void notContainsInvertsContains() {
        Expression rule = new FieldExpr("window.text", Operator.NOT_CONTAINS, List.of("上门"));

        assertTrue(evaluate(rule, MapEvalContext.builder().set("window.text", "请您按时还款").build()));
        assertFalse(evaluate(rule, MapEvalContext.builder().set("window.text", "我们上门核实").build()));
    }

    @Test
    void matchesUsesSubstringSemantics() {
        Expression rule = new FieldExpr("window.text", Operator.MATCHES,
                "(可以|给你|帮你).{0,6}(免|减免|打折|少还|优惠)");

        assertTrue(evaluate(rule, MapEvalContext.builder()
                .set("window.text", "我可以给你减免一部分").build()));
        assertFalse(evaluate(rule, MapEvalContext.builder()
                .set("window.text", "请您按合同还款").build()));
    }

    @Test
    void notMatchesDetectsMissingIdentityStatement() {
        Expression rule = new FieldExpr("transcript.head60s", Operator.NOT_MATCHES,
                "(我是|这里是).{0,15}(公司|委托方|催收|客服)");

        assertTrue(evaluate(rule, MapEvalContext.builder()
                .set("transcript.head60s", "你欠的钱什么时候还").build()));
        assertFalse(evaluate(rule, MapEvalContext.builder()
                .set("transcript.head60s", "我是XX公司的客服，受委托核实一下").build()));
    }

    @Test
    void missingFieldNeverMatches() {
        Expression rule = new FieldExpr("todayCallCount", Operator.GTE, 3);
        MapEvalContext empty = MapEvalContext.builder().build();

        assertFalse(evaluate(rule, empty));
        // 取反规则同样不因"缺数据"而误报
        assertFalse(evaluate(new NotExpr(rule), empty));
    }

    @Test
    void allRequiresEveryChild() {
        Expression rule = new AllExpr(List.of(
                new FieldExpr("duration", Operator.LT, 30),
                new FieldExpr("status", Operator.EQ, "COMPLETED")));

        assertTrue(evaluate(rule, MapEvalContext.builder()
                .set("duration", 20).set("status", "COMPLETED").build()));
        assertFalse(evaluate(rule, MapEvalContext.builder()
                .set("duration", 20).set("status", "ACTIVE").build()));
        assertFalse(evaluate(rule, MapEvalContext.builder()
                .set("duration", 60).set("status", "COMPLETED").build()));
    }

    @Test
    void anyRequiresOneChild() {
        Expression rule = new AnyExpr(List.of(
                new FieldExpr("window.text", Operator.CONTAINS_ANY, List.of("公安")),
                new FieldExpr("window.text", Operator.CONTAINS_ANY, List.of("法院"))));

        assertTrue(evaluate(rule, MapEvalContext.builder()
                .set("window.text", "我是法院的").build()));
        assertFalse(evaluate(rule, MapEvalContext.builder()
                .set("window.text", "请您还款").build()));
    }

    @Test
    void notInvertsChildExpression() {
        Expression child = new FieldExpr("inBlacklist", Operator.EQ, true);
        MapEvalContext ctx = MapEvalContext.builder().set("inBlacklist", false).build();

        assertTrue(evaluate(new NotExpr(child), ctx));
        assertFalse(evaluate(child, ctx));
    }

    @Test
    void neOnMissingFieldIsNotAHit() {
        // 缺数据时连 NE 都不算命中：未知 != false
        assertFalse(evaluate(new FieldExpr("status", Operator.NE, "COMPLETED"),
                MapEvalContext.builder().build()));
    }

    @Test
    void numericStringsCompareAsNumbers() {
        MapEvalContext ctx = MapEvalContext.builder().set("duration", "20").build();

        assertTrue(evaluate(new FieldExpr("duration", Operator.LT, 30), ctx));
        assertTrue(evaluate(new FieldExpr("duration", Operator.EQ, 20), ctx));
    }

    @Test
    void instantValuesCompareChronologically() {
        MapEvalContext ctx = MapEvalContext.builder()
                .set("startedAt", java.time.Instant.parse("2026-12-03T10:00:00Z"))
                .build();

        assertTrue(evaluate(new FieldExpr("startedAt", Operator.LT, "2026-12-03T11:00:00Z"), ctx));
        assertTrue(evaluate(new FieldExpr("startedAt", Operator.EQ, "2026-12-03T10:00:00Z"), ctx));
        assertFalse(evaluate(new FieldExpr("startedAt", Operator.GT, "2026-12-03T11:00:00Z"), ctx));
    }

    @Test
    void typeMismatchFailsLoudly() {
        Predicate<EvalContext> predicate = compiler.compile(
                new FieldExpr("duration", Operator.CONTAINS_ANY, List.of("30")));
        MapEvalContext ctx = MapEvalContext.builder().set("duration", 30).build();

        assertThrows(IllegalArgumentException.class, () -> predicate.test(ctx));
    }
}
