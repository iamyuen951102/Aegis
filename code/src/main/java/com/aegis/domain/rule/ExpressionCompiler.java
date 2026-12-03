package com.aegis.domain.rule;

import java.util.function.Predicate;

/**
 * 谓词编译器：Expression（数据） -> Predicate（可执行）
 *
 * 编译一次、执行 N 次，避免在每次请求中重复解析 YAML 或构建逻辑树。
 */
public interface ExpressionCompiler {

    Predicate<EvalContext> compile(Expression expression);
}
