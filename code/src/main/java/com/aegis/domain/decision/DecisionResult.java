package com.aegis.domain.decision;

import com.aegis.domain.model.DecisionId;
import java.time.Instant;
import java.util.List;

/**
 * 决策结果：sealed interface 确保编译期穷举
 * 
 * 这是 JDK 21 的正确用法，而不是用 JDK 21 编译 JDK 8 的代码
 * 
 * 使用 sealed interface 的好处：
 * 1. 编译期穷举所有可能的决策类型
 * 2. 新增决策类型时，所有 switch 表达式会编译报错，强制处理
 * 3. 类型安全，避免运行时类型转换错误
 */
public sealed interface DecisionResult
    permits Pass, Block, Warn, AllowDegraded {
    
    DecisionId decisionId();
    Instant decidedAt();
}
