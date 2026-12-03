package com.aegis.domain.rule;

/**
 * 规则表达式树
 *
 * 设计要点：
 * 1. sealed：编译器对分支穷举，新增节点类型时编译期即报错
 * 2. 表达式是纯数据（可反序列化、可存库、可对比 diff），谓词由编译器生成
 */
public sealed interface Expression
        permits FieldExpr, AllExpr, AnyExpr, NotExpr {
}
